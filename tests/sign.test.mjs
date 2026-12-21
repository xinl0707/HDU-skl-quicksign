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
