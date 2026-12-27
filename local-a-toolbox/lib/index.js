// 工具箱：把本机所有带原生界面的插件摊在一个面板里。
// 加号面板全局只放 8 个插件工具，超出的在 App 里没有入口提示；
// 这个面板占 1 个加号位，进来能看到全部，并说明每个插件长在哪儿。
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

export const name = 'local-a-toolbox'

const MAX_TOOL_SLOTS = 8

function text(value, fallback = '') {
  if (!value) return fallback
  if (typeof value === 'string') return value
  return value.zh || value.en || fallback
}

function profileDir() {
  const home = process.env.DSH_HOME || path.join(os.homedir(), '.dsh')
  return path.join(home, 'profiles', 'web')
}

function listPlugins() {
  const root = profileDir()
  let pkg
  try {
    pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'))
  } catch {
    return []
  }
  const bundles = pkg?.dsh?.profile?.bundles ?? []
  const out = []
  for (const bundle of bundles) {
    const dir = path.join(root, 'node_modules', bundle)
    let manifest
    try {
      manifest = JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8'))
    } catch {
      continue
    }
    const dshGo = manifest.dshGo
    if (!dshGo) continue
    const contributes = dshGo.contributes ?? {}
    const tools = (contributes['composer.tools'] ?? []).map((row) => text(row.label, row.id))
    const panels = (contributes.panels ?? []).map((row) => text(row.title, row.id))
    const strip = (contributes['composer.strip'] ?? []).map((row) => text(row.text ?? row.id, row.id))
    const actions = (contributes['composer.actions'] ?? []).map((row) => text(row.label, row.id))
    if (tools.length === 0 && panels.length === 0 && strip.length === 0 && actions.length === 0) continue
    out.push({ id: manifest.name, title: text(dshGo.title, manifest.name), tools, panels, strip, actions })
  }
  out.sort((a, b) => a.id.localeCompare(b.id))
  return out
}

function summarise(row) {
  const parts = []
  if (row.tools.length > 0) parts.push('加号 ' + row.tools.join('/'))
  if (row.actions.length > 0) parts.push('胶囊 ' + row.actions.join('/'))
  if (row.panels.length > 0) parts.push('面板 ' + row.panels.join('/'))
  if (row.strip.length > 0) parts.push('状态条 ' + row.strip.join('/'))
  return parts.join(' · ')
}

function catalogue() {
  const rows = listPlugins()
  const withTools = rows.filter((row) => row.tools.length > 0)
  return { rows, withTools }
}

export function apply(ctx) {
  ctx.inject(['dshGo'], (ctx) => {
    ctx.dshGo.panel('toolbox', {
      view: (scope, caps) => {
        const { rows, withTools } = catalogue()
        const items = rows.map((row, index) => {
          const inSlots = row.tools.length > 0
          const visible = inSlots && index < MAX_TOOL_SLOTS
          return {
            title: row.title,
            subtitle: summarise(row),
            trailing: inSlots ? (visible ? '加号可见' : '超出 8 个') : '仅在面板',
            icon: row.tools.length > 0 ? 'tool' : 'panel',
            tone: inSlots && !visible ? 'warn' : undefined,
            action: { id: 'where', args: { id: row.id } },
          }
        })
        return {
          type: 'stack',
          children: [
            { type: 'text', text: `已装 ${rows.length} 个带界面的插件；加号面板全局只放 ${MAX_TOOL_SLOTS} 个。`, tone: 'muted' },
            items.length > 0
              ? { type: 'list', items }
              : { type: 'text', text: '还没有带界面的插件', tone: 'muted' },
            {
              type: 'actions',
              items: [
                { label: '复制清单', action: 'copy' },
                { label: '刷新', action: 'refresh' },
              ],
            },
            { type: 'callout', text: '标「超出 8 个」的插件仍然可用：对话列表底部的圆键 → 全部功能 → 插件。', tone: 'info' },
          ],
        }
      },
      actions: {
        where: (scope, event) => {
          const wanted = event?.value?.id
          const row = listPlugins().find((entry) => entry.id === wanted)
          if (!row) return { toast: '找不到这个插件' }
          return { toast: summarise(row).slice(0, 40) }
        },
        copy: () => {
          const lines = listPlugins().map((row) => `- ${row.title}（${row.id}）：${summarise(row)}`)
          if (lines.length === 0) return { toast: '没有可复制的插件' }
          return { copy: lines.join('\n').slice(0, 8000), toast: '清单已复制' }
        },
        refresh: () => ({ refresh: true }),
      },
    })
  })
}
