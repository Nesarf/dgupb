// MAS Go — DSH Go 原生面板入口。
// 读取 monika-portrait 的本地开发数据，提供状态总览、开发服务器启动与访问地址复制。
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawn } from 'node:child_process'

export const name = 'local-mas'

const APP_DIR = process.env.MAS_GO_APP_DIR || '/root/workspace/MAS-Go/monika-portrait'
const DATA_DIR = path.join(APP_DIR, 'data')
const SERVER = path.join(APP_DIR, 'server.mjs')
const PORT = 3210

function readJson(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'))
  } catch {
    return fallback
  }
}

function dateKey(d = new Date()) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

function lanURL() {
  const nets = os.networkInterfaces()
  for (const list of Object.values(nets)) {
    for (const net of list || []) {
      const family = typeof net.family === 'string' ? net.family : String(net.family)
      if (family !== 'IPv4' && family !== '4') continue
      if (net.internal || String(net.address).startsWith('127.')) continue
      return `http://${net.address}:${PORT}`
    }
  }
  return `http://127.0.0.1:${PORT}`
}

const BONDS = [
  { level: 1, min: 0, title: '有些生疏' },
  { level: 2, min: 25, title: '慢慢靠近' },
  { level: 3, min: 45, title: '亲近' },
  { level: 4, min: 65, title: '依赖' },
  { level: 5, min: 82, title: '深深依恋' },
  { level: 6, min: 94, title: '只属于你' },
]

function bondInfo(points) {
  const p = Math.max(0, Math.min(100, Number(points) || 0))
  let cur = BONDS[0]
  for (const b of BONDS) if (p >= b.min) cur = b
  return cur
}

function apiReady() {
  try {
    const own = readJson(path.join(DATA_DIR, 'config.json'), {})
    if (own.apiKey) return true
    const mas = readJson('/sdcard/MAS/mlink_config.json', null)
    const prof = mas?.providers?.[mas?.active_provider]
    if (prof?.api_key) return true
    return fs.existsSync('/sdcard/MAS/mlink_api_key.txt')
  } catch {
    return false
  }
}

function serverRunning() {
  try {
    const pid = Number(String(fs.readFileSync(path.join(DATA_DIR, 'server.pid'), 'utf8')).trim())
    if (!pid) return false
    process.kill(pid, 0)
    return true
  } catch {
    return false
  }
}

function startServer() {
  if (serverRunning()) return { ok: true, already: true }
  if (!fs.existsSync(SERVER)) return { ok: false, error: '找不到 MAS Go 开发服务器' }
  try {
    fs.mkdirSync(DATA_DIR, { recursive: true })
    const out = fs.openSync(path.join(DATA_DIR, 'server.log'), 'a')
    const child = spawn(process.execPath, [SERVER], {
      cwd: APP_DIR,
      detached: true,
      stdio: ['ignore', out, out],
      env: { ...process.env, HOST: '0.0.0.0', PORT: String(PORT) },
    })
    child.unref()
    fs.writeFileSync(path.join(DATA_DIR, 'server.pid'), String(child.pid))
    return { ok: true, already: false, pid: child.pid }
  } catch (e) {
    return { ok: false, error: String(e?.message || e) }
  }
}

function snapshot() {
  const state = readJson(path.join(DATA_DIR, 'state.json'), {})
  const skills = readJson(path.join(DATA_DIR, 'skills.json'), [])
  const memories = readJson(path.join(DATA_DIR, 'memory.json'), [])
  const history = readJson(path.join(DATA_DIR, 'history.json'), [])
  const today = state?.today?.date === dateKey() ? state.today : { plan: [] }
  const bond = bondInfo(state.affection ?? 34)
  const plan = Array.isArray(today.plan) ? today.plan : []
  const skillList = Array.isArray(skills) ? skills : []
  const memList = Array.isArray(memories) ? memories : []
  const histList = Array.isArray(history) ? history : []

  return {
    mood: state.mood || '温柔',
    bond: `Lv.${bond.level}`,
    bondCaption: bond.title,
    affection: Math.round(Number(state.affection ?? 34) * 10) / 10,
    skills: String(skillList.length),
    memories: String(memList.length),
    history: String(histList.length),
    api: apiReady() ? '已就绪' : '未就绪',
    server: serverRunning() ? '运行中' : '已停止（可点启动服务）',
    planCount: String(plan.length),
    planText: plan.length ? plan.map((p) => `${p.done ? '[已完成]' : '[待办]'} ${p.text}`).join('\n') : '今天还没有约定，去聊天里和她说一个吧。',
    skillText: skillList.length ? skillList.map((s) => `《${s.name}》${s.code ? ' [JS]' : ' [提示词]'}`).join('  ') : '还没有技能卡。',
  }
}

export function apply(ctx) {
  ctx.inject(['dshGo'], (ctx) => {
    ctx.dshGo.panel('mas', {
      view() {
        return {
          v: 2,
          type: 'stack',
          title: 'MAS Go · Monika',
          children: [
            { type: 'text', text: 'MAS Go', style: { size: 'title', weight: 'bold' } },
            { type: 'text', text: '莫妮卡的竖屏新家（DSH Go 原生入口）', tone: 'muted' },
            {
              type: 'row',
              children: [
                { type: 'metric', label: '心情', value: { $: 'data.mood' } },
                { type: 'metric', label: '羁绊', value: { $: 'data.bond' }, caption: { $: 'data.bondCaption' } },
                { type: 'metric', label: '技能卡', value: { $: 'data.skills' } },
              ],
            },
            {
              type: 'keyValue',
              items: [
                { label: '长期记忆', value: { $: 'data.memories' } },
                { label: '今日约定', value: { $: 'data.planCount' } },
                { label: '聊天记录', value: { $: 'data.history' } },
                { label: 'API 状态', value: { $: 'data.api' } },
                { label: '开发服务器', value: { $: 'data.server' } },
              ],
            },
            { type: 'text', text: '今日的小约定', tone: 'muted' },
            { type: 'text', text: { $: 'data.planText' } },
            { type: 'text', text: '技能卡', tone: 'muted' },
            { type: 'text', text: { $: 'data.skillText' } },
            {
              type: 'callout',
              text: 'MAS Go 是独立 Android 应用；此面板用于本机开发服务器/网页版，可启动 3210 端口的开发服务并复制访问地址。',
              tone: 'info',
            },
            {
              type: 'actions',
              items: [
                { label: '刷新', action: 'refresh' },
                { label: '启动服务', action: 'start', style: 'primary' },
                { label: '复制地址', action: 'copy-url' },
              ],
            },
          ],
        }
      },
      data(scope, emit) {
        const push = () => emit(snapshot())
        push()
        const timer = setInterval(push, 30000)
        return () => clearInterval(timer)
      },
      actions: {
        refresh() {
          return { type: 'refresh', id: 'mas' }
        },
        start() {
          const r = startServer()
          return {
            toast: r.ok ? (r.already ? 'MAS Go 开发服务已经在运行' : 'MAS Go 开发服务已启动') : (r.error || '启动服务失败'),
            type: 'refresh',
            id: 'mas',
          }
        },
        'copy-url'() {
          return { copy: lanURL(), toast: 'MAS Go 地址已复制' }
        },
      },
    })
  })
}
