import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'

const source = readFileSync(new URL('../app/src/main/java/dev/xinl0707/quicksign/SignInjector.kt', import.meta.url), 'utf8')
const [, detect, , fill] = source.split('"""')
function probe(hash) {
  const document = { getElementById: () => null, querySelector: () => null, body: {innerText: '签到完成'} }
  return JSON.parse(runInNewContext(detect, {window: { location: { hash } }, document}))
}

test('only detail routes expose result text', () => {
  for (const hash of ['#/sign/in/detail', '#/sign/in/detail/?id=1', '#/sign/in/detail?id=2'])
    assert.equal(probe(hash).detail, '签到完成')
  for (const hash of ['#/sign/in', '#/sign/in/details', '#/home?next=#/sign/in/detail']) {
    assert.equal(probe(hash).signed, false)
    assert.equal(probe(hash).detail, '')
  }
})

test('fill cannot run on another origin or a stale route', () => {
  for (const location of [
    {origin:'https://example.org', hash:'#/sign/in'},
    {origin:'https://skl.hdu.edu.cn', hash:'#/sign/in/detail'}
  ]) {
    const window = {}
    runInNewContext(fill.replace('$code', '1234'), {window, location})
    assert.equal(window.__quickSignRun, undefined)
  }
})

test('each browser reports its own incomplete input without consuming it', () => {
  const document = {getElementById: () => null, querySelector: () => null}
  const location = {hash: '#/sign/in'}
  const a = {location, __fillDone: 'fail', __fillFail: 'not-empty'}
  const b = {location, __fillDone: true}
  const state = window => JSON.parse(runInNewContext(detect, {window, document}))
  assert.equal(state(a).fillError, 'not-empty')
  assert.equal(state(b).fillError, '')
  assert.equal(state(b).filled, true)
  assert.equal(state(a).filled, false)
  assert.equal(state(a).fillError, 'not-empty')
})

function toastPage(initial) {
  const timers = [], entered = []
  const location = {origin:'https://skl.hdu.edu.cn', hash:'#/sign/in'}
  const window = {location}
  const keys = [...'0123'].map(textContent => ({textContent, click() { entered.push(textContent) }}))
  const alert = {textContent:initial, getClientRects: () => [1], querySelector: () => null}
  let alerts = [alert], observe
  const document = {
    body:{innerText:''}, getElementById: () => null,
    querySelector: s => s === '.van-number-keyboard' ? {getBoundingClientRect: () => ({width:200,height:100})} : null,
    querySelectorAll: s => s.startsWith('.van-toast') ? alerts :
      s.startsWith('.van-key__wrapper') ? keys :
      s === '.van-password-input__item' ? entered.map(textContent => ({textContent})) : []
  }
  class MutationObserver {
    constructor(callback) { observe = callback }
    observe() {}
    disconnect() { observe = null }
  }
  const ctx = {window, location, document, MutationObserver, setTimeout: (f, ms) => { if(ms < 10000) timers.push(f) }}
  runInNewContext(fill.replace('$code', '0123'), ctx)
  const state = () => JSON.parse(runInNewContext(detect, ctx))
  assert.equal(state().rejected, '')
  while (timers.length) timers.shift()()
  assert.equal(entered.join(''), '0123')
  return {state, toast(text) { alert.textContent = text; alerts = text ? [alert] : []; observe?.() }}
}

test('reused Vant toast, disappearing between polls, stays scoped to one browser', () => {
  const a = toastPage('签到码错误'), b = toastPage('')
  assert.equal(a.state().rejected, '')
  a.toast('正在验证中...')
  a.toast('签到码不存在，不要玩我！')
  a.toast('')
  assert.equal(a.state().rejected, '签到码不存在，不要玩我！')
  assert.equal(b.state().rejected, '')
})

test('old, network and verification notices cannot reject a code', () => {
  const p = toastPage('签到码无效')
  for (const text of ['签到码无效', '网络连接超时', '人机验证失败', '未签到成功的同学，请找老师补签', '签到完成']) {
    p.toast(text)
    assert.equal(p.state().rejected, '')
    assert.equal(p.state().signed, false)
  }
  p.toast('')
  p.toast('签到码错误')
  assert.equal(p.state().rejected, '签到码错误')
})

test('two independent keypads with the same code can finish differently', () => {
  function keypad(digits) {
    const timers = [], entered = []
    const location = {origin:'https://skl.hdu.edu.cn', hash:'#/sign/in'}
    const window = {location}
    const keys = [...digits].map(textContent => ({
      textContent, click() { entered.push(textContent) }
    }))
    const document = {
      getElementById: () => null,
      querySelector: selector => selector === '.van-number-keyboard'
        ? {getBoundingClientRect: () => ({width:200,height:100})} : null,
      querySelectorAll: selector => {
        if (selector.startsWith('.van-key__wrapper')) return keys
        if (selector === '.van-password-input__item') return entered.map(textContent => ({textContent}))
        return []
      }
    }
    const context = {window, location, document, setTimeout: f => timers.push(f)}
    runInNewContext(fill.replace('$code', '0123'), context)
    return {timers, entered, probe: () => JSON.parse(runInNewContext(detect, context))}
  }
  const a = keypad('0123'), b = keypad('013')
  for (let n = 0; n < 30 && (a.timers.length || b.timers.length); n++) {
    a.timers.shift()?.()
    b.timers.shift()?.()
  }
  assert.equal(a.entered.join(''), '0123')
  assert.equal(a.probe().filled, true)
  assert.equal(a.probe().signed, false)
  assert.equal(b.entered.join(''), '01')
  assert.equal(b.probe().fillError, 'no-key:2')
})
