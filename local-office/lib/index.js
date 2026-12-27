// local-office — DSH Go 原生的文档读取插件。
// 从 MAS Go 的 office_read 思路重写：手机选文档 → 宿主 LibreOffice 提取文字 → 面板查看/复制。
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawn } from 'node:child_process'

export const name = 'local-office'

const SOFFICE = '/usr/bin/soffice'
const MAX_BYTES = 8 * 1024 * 1024
const MAX_CHARS = 5000
const TIMEOUT_MS = 45_000

const WRITER_EXT = new Set(['docx', 'doc', 'odt', 'rtf', 'txt', 'md'])
const CALC_EXT = new Set(['xlsx', 'xls', 'ods', 'csv'])
const IMPRESS_EXT = new Set(['pptx', 'ppt', 'odp'])
const HTML_EXT = new Set(['html', 'htm'])
const PDF_EXT = new Set(['pdf'])

let last = null

function stripHtml(text) {
  return String(text || '')
    .replace(/<script[\s\S]*?<\/script>/gi, ' ')
    .replace(/<style[\s\S]*?<\/style>/gi, ' ')
    .replace(/<noscript[\s\S]*?<\/noscript>/gi, ' ')
    .replace(/<\/(p|div|li|tr|h[1-6]|br)>/gi, '\n')
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<[^>]+>/g, ' ')
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .replace(/[ \t]{2,}/g, ' ')
    .trim()
}

function safeName(name) {
  const base = path.basename(String(name || 'document'))
  const cleaned = base.replace(/[^\w.\-\u4e00-\u9fff]+/g, '_').slice(0, 80)
  return cleaned || 'document'
}

function runSoffice(args, timeoutMs = TIMEOUT_MS) {
  return new Promise((resolve, reject) => {
    let stderr = ''
    const child = spawn(SOFFICE, args, { stdio: ['ignore', 'pipe', 'pipe'] })
    const timer = setTimeout(() => {
      try { child.kill('SIGKILL') } catch { /* ignore */ }
      reject(new Error('文档处理超时'))
    }, timeoutMs)
    child.stderr.on('data', (d) => { stderr += d.toString() })
    child.on('error', (e) => { clearTimeout(timer); reject(e) })
    child.on('close', (code) => {
      clearTimeout(timer)
      if (code === 0) resolve()
      else reject(new Error(stderr.trim().slice(-180) || `LibreOffice 退出码 ${code}`))
    })
  })
}

async function extractDocument(filePath, ext) {
  const dir = path.dirname(filePath)
  const base = path.basename(filePath, path.extname(filePath))
  const outDir = path.join(dir, 'out')
  const profile = path.join(dir, 'lo-profile')
  fs.mkdirSync(outDir, { recursive: true })
  const common = [`-env:UserInstallation=file://${profile}`, '--headless', '--norestore', '--nolockcheck']

  if (WRITER_EXT.has(ext) || CALC_EXT.has(ext) || IMPRESS_EXT.has(ext) || HTML_EXT.has(ext) || PDF_EXT.has(ext)) {
    let filter
    let expectExt
    if (WRITER_EXT.has(ext) && !HTML_EXT.has(ext)) {
      filter = 'txt:Text (encoded):UTF8'
      expectExt = '.txt'
    } else if (CALC_EXT.has(ext)) {
      filter = 'csv:Text - txt - csv (StarCalc):44,34,76'
      expectExt = '.csv'
    } else {
      // Impress / HTML / PDF：先核成 HTML，再在宿主侧剥标签。
      filter = 'html:HTML (StarWriter)'
      if (IMPRESS_EXT.has(ext) || PDF_EXT.has(ext)) filter = 'html'
      expectExt = '.html'
    }
    await runSoffice([...common, '--convert-to', filter, '--outdir', outDir, filePath])
    const produced = fs.readdirSync(outDir).find((f) => path.extname(f).toLowerCase() === expectExt)
    if (!produced) throw new Error('LibreOffice 没有产出文本')
    const raw = fs.readFileSync(path.join(outDir, produced), 'utf8')
    return expectExt === '.html' && !HTML_EXT.has(ext) ? stripHtml(raw) : raw
  }
  throw new Error(`暂不支持 .${ext || '?'} 文档`)
}

function snapshot() {
  if (!last) {
    return {
      stateText: '等待选择',
      name: '—',
      format: '—',
      chars: '0',
      text: '选择一份 Word、Excel、PPT 或 PDF 文档后，这里会显示提取出的文字。',
    }
  }
  return {
    stateText: last.truncated ? '已读取（内容过长已截断）' : '已读取',
    name: last.name,
    format: last.format,
    chars: String(last.chars),
    text: last.text,
  }
}

function truncateText(raw) {
  const text = String(raw || '').trim()
  const runes = Array.from(text)
  const truncated = runes.length > MAX_CHARS
  return { text: runes.slice(0, MAX_CHARS).join(''), chars: runes.length, truncated }
}

export function apply(ctx) {
  ctx.inject(['dshGo'], (ctx) => {
    const go = ctx.dshGo
    go.panel('office', {
      view(scope, caps) {
        const canPick = Boolean(caps?.features?.includes('files'))
        return {
          v: 2,
          type: 'stack',
          title: '文档读取',
          children: [
            { type: 'text', text: '选择手机里的文档，用宿主 LibreOffice 提取文字；单次最多显示 5000 字。', tone: 'muted' },
            ...(canPick ? [] : [{ type: 'callout', text: '当前 App 未协商文件选择能力，更新 DSH Go 后再试。', tone: 'warn' }]),
            {
              type: 'keyValue',
              items: [
                { label: '状态', value: { $: 'data.stateText' } },
                { label: '文件', value: { $: 'data.name' } },
                { label: '格式', value: { $: 'data.format' } },
                { label: '总字数', value: { $: 'data.chars' } },
              ],
            },
            { type: 'text', text: { $: 'data.text' } },
            {
              type: 'actions',
              items: [
                { label: '选择文档', action: 'pick' },
                { label: '复制文字', action: 'copy' },
                { label: '清空', action: 'clear' },
              ],
            },
          ],
        }
      },
      data(scope, emit) {
        emit(snapshot())
        return () => {}
      },
      actions: {
        pick() {
          return { type: 'pickFile', action: 'picked', maxFiles: 1 }
        },
        picked(scope, event) {
          const value = event?.value
          if (!value || value.status !== 'selected' || !Array.isArray(value.files) || value.files.length === 0) {
            if (value?.status === 'error') return { toast: '选择文件失败' }
            return { toast: '没有选择文档' }
          }
          const file = value.files[0]
          let bytes
          try {
            bytes = go.readPickedFile(file.handle)
          } catch (e) {
            return { toast: '读取文件失败，请重试' }
          }
          const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || [])
          if (data.byteLength === 0) return { toast: '文件是空的' }
          if (data.byteLength > MAX_BYTES) return { toast: '文件超过 8 MB 上限' }

          const original = String(file.name || 'document')
          const ext = path.extname(original).toLowerCase().replace(/^\./, '')
          const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'dshgo-office-'))
          const clean = safeName(original)
          const input = path.join(tmpRoot, clean)
          fs.writeFileSync(input, Buffer.from(data))

          return {
            pending: { label: '正在读取文档', timeoutMs: 60_000 },
            result: async (signal) => {
              try {
                if (signal?.aborted) return { toast: '已取消读取' }
                const raw = await extractDocument(input, ext)
                if (signal?.aborted) return { toast: '已取消读取' }
                const { text, chars, truncated } = truncateText(raw)
                if (!text) return { toast: '没有提取到文字' }
                last = { name: original.slice(0, 80), format: ext.toUpperCase(), chars, truncated, text }
                return { type: 'patch', id: 'office', data: snapshot(), toast: `已读取 ${chars} 字` }
              } catch (e) {
                const msg = String(e?.message || e).slice(0, 28)
                return { toast: `读取失败：${msg}` }
              } finally {
                try { fs.rmSync(tmpRoot, { recursive: true, force: true }) } catch { /* ignore */ }
              }
            },
          }
        },
        copy() {
          if (!last) return { toast: '先选择一份文档' }
          return { copy: last.text, toast: '文档文字已复制' }
        },
        clear() {
          last = null
          return { type: 'patch', id: 'office', data: snapshot(), toast: '已清空' }
        },
      },
    })
  })
}
