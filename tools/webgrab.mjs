#!/usr/bin/env node
// webgrab: open a URL in headless Chromium, print the rendered title/text, optionally screenshot.
// Default viewport is 1920x1080; use --width/--height to override.
// usage: node webgrab.mjs <url> [--tor] [--shot out.png] [--full-page] [--load-more]
//        [--width 1920] [--height 1080] [--wait ms] [--text-chars N]
import { chromium } from 'playwright-core'

const args = process.argv.slice(2)
const url = args.find((a) => !a.startsWith('--'))
const useTor = args.includes('--tor')
const fullPage = args.includes('--full-page')
const loadMore = args.includes('--load-more')

function argValue(name, fallback) {
  const idx = args.indexOf(name)
  return idx >= 0 && idx + 1 < args.length ? args[idx + 1] : fallback
}

const shotPath = argValue('--shot', null)
const waitMs = Number(argValue('--wait', 1500))
const textChars = Number(argValue('--text-chars', 2000))
// 1080p floor: viewport is never smaller than 1920x1080 unless explicitly raised.
const width = Math.max(1920, Number(argValue('--width', 1920)) || 1920)
const height = Math.max(1080, Number(argValue('--height', 1080)) || 1080)

if (!url) {
  console.error('usage: node webgrab.mjs <url> [--tor] [--shot out.png] [--full-page] [--load-more] [--width 1920] [--height 1080] [--wait ms] [--text-chars N]')
  process.exit(2)
}

const browser = await chromium.launch({ args: ['--no-sandbox', '--disable-dev-shm-usage'] })
const context = useTor
  ? await browser.newContext({ viewport: { width, height }, proxy: { server: 'socks5://127.0.0.1:9050' } })
  : await browser.newContext({ viewport: { width, height } })
const page = await context.newPage()
await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 })
await page.waitForTimeout(waitMs)

if (loadMore) {
  for (let i = 0; i < 20; i++) {
    const more = page.locator('button:has-text("Load more"), a:has-text("Load more")')
    if ((await more.count()) === 0) break
    await more.first().click()
    await page.waitForTimeout(1200)
  }
}

console.log('url:', page.url())
console.log('title:', await page.title())
const text = await page.evaluate(() => (document.body ? document.body.innerText : ''))
console.log('text:', text.slice(0, textChars).replace(/\n{2,}/g, '\n'))

if (shotPath) {
  await page.screenshot({ path: shotPath, fullPage })
  console.log('screenshot:', shotPath)
}
await browser.close()
