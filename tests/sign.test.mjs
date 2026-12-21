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

test('only a fresh explicit rejection after key four is actionable', () => {
  const alert = {innerText: '签到码错误', getClientRects: () => [1]}
  const document = {getElementById: () => null, querySelector: s => s.startsWith('.van-toast') ? alert : null}
  const window = {location: {hash: '#/sign/in'}, __quickSignRun: {}}
  const state = () => JSON.parse(runInNewContext(detect, {window, document}))
  assert.equal(state().rejected, '')
  window.__quickSignRun.lastKey = true
  window.__quickSignRun.previousAlert = alert
  assert.equal(state().rejected, '')
  window.__quickSignRun.previousAlert = null
  assert.equal(state().rejected, '签到码错误')
  alert.innerText = '签到完成'
  assert.equal(state().rejected, '')
  assert.equal(state().signed, false)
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
