package dev.xinl0707.quicksign


/**
 * 注入到上课啦签到系统页面里的 JavaScript 引擎。
 *
 * 结构分析结论（基于 skl.hdu.edu.cn 前端源码）：
 * - /sign/in 密令签到页：Vant 4 位密码输入 + Vant 数字键盘（按键只响应 touch 事件）+ 阿里云滑块验证 + 定位
 * - /sign/in/valid 图片验证码页：同样的 4 位输入组件，输满自动提交 /checkIn/valid-code
 * - 登录页：数字杭电 SSO 统一认证（sso.hdu.edu.cn），账号密码同数字杭电
 * - 输入 4 位码后站点自己会触发滑块验证并提交，App 只需要把数字"打"进键盘即可
 *
 * 注入可靠性要点（真机实测后修复）：
 * - Vant 密码输入框显示的是圆点（.van-password-input__item-icon），不显示数字，
 *   不能用"读取文本"做校验，否则会误判失败并重复按同一个键（2588 会变成 2222）；
 *   改为统计已填圆点数量做校验，确认按键未生效才允许重按（最多 2 次/键）。
 * - 按键只响应 touchstart/touchend，用合成 TouchEvent 模拟；先按可见键盘，找不到再全量找。
 * - 输入前先清空页面上残留的输入，避免上一轮失败留下脏数据。
 */
object SignInjector {

    const val HOME_URL = "https://skl.hdu.edu.cn/#/sign/in"

    /** 页面状态探测：返回 JSON 字符串 */
    val JS_DETECT_STATE: String = """
        (function(){
          var sign = !!document.getElementById('captcha-trigger-btn');
          var sign2 = !!document.querySelector('.stu-sign');
          var loc = !!document.querySelector('.sign-page .tip-item.location');
          var hash = window.location.hash || '';
          var signed = /^#\/sign\/in\/detail\/?(?:[?]|$)/.test(hash);
          var detail = signed && document.body ? document.body.innerText.slice(0, 12000) : '';
          var run = window.__quickSignRun;
          var rejected = '';
          if (hash.split('?')[0] === '#/sign/in' && run && run.lastKey) {
            if (run.capture) run.capture();
            rejected = run.rejected || '';
          }
          return JSON.stringify({onForm: hash.split("?")[0] === "#/sign/in", rejected: rejected, sign: sign, sign2: sign2, loc: loc, signed: signed, detail: detail,
            fillError: window.__fillDone === 'fail' ? String(window.__fillFail || '') : '',
            filled: window.__fillDone === true});
        })()
    """.trimIndent()

    /**
     * 自动输入 4 位签到码：模拟 touch 事件点击 Vant 数字键盘按键。
     * v1.5 重写为「盲输 + 整体校验 + 整体重试」：
     * - 不再依赖中间步计数前进（旧版若计数误判会反复重按同一键，导致 2345→2222）；
     * - 每个键间隔 300ms 依次点击，全部输完后再校验总数；
     * - 总数不对才清残留整体重试一次（保留最后一次校验错误信息）；
     * - 注入前先确保键盘显示（Vant 键盘未显示时按键 DOM 不存在，先 click 密码框拉起）。
     */
    fun jsFillCode(code: String): String {
        return """
            (function(code){
              if (location.origin !== 'https://skl.hdu.edu.cn' || location.hash.split('?')[0] !== '#/sign/in') return;
              var previous = window.__quickSignRun;
              if (previous && previous.stop) previous.stop();
              var run = window.__quickSignRun = {};
              function current() {
                return window.__quickSignRun === run && location.hash.split('?')[0] === '#/sign/in';
              }
              window.__fillDone = null;
              window.__fillFail = null;

              function visible(el){
                try {
                  var r = el.getBoundingClientRect();
                  return r.width > 0 && r.height > 0;
                } catch(e) { return true; }
              }

              // 找数字键：优先 .van-key 键体，wrapper 兜底；排除删除/清空键
              function findKey(d){
                var all = document.querySelectorAll('.van-key__wrapper, .van-key');
                var cands = [];
                for (var i = 0; i < all.length; i++) {
                  var el = all[i];
                  if (el.classList && (el.classList.contains('van-key--delete') || el.classList.contains('van-key--clear'))) continue;
                  var t = (el.textContent || '').replace(/\s+/g, '');
                  if (t === String(d)) cands.push(el);
                }
                if (!cands.length) return null;
                for (var j = 0; j < cands.length; j++) {
                  var el = cands[j];
                  if (el.classList && el.classList.contains('van-key') && visible(el)) return el;
                }
                for (var k = 0; k < cands.length; k++) { if (visible(cands[k])) return cands[k]; }
                return cands[0];
              }

              function findDelete(){
                var els = document.querySelectorAll('.van-key--delete');
                for (var i = 0; i < els.length; i++) { if (visible(els[i])) return els[i]; }
                return els.length ? els[0] : null;
              }

              // 已填位数：圆点 icon（掩码模式）或每格最后一个数字（明文模式，排除光标干扰）
              function filledCount(){
                var icons = document.querySelectorAll('.van-password-input__item-icon');
                if (icons.length > 0) {
                  var n = 0;
                  for (var i = 0; i < icons.length; i++) {
                    var item = (icons[i].closest && icons[i].closest('.van-password-input__item')) || icons[i].parentElement;
                    if (visible(item)) n++;
                  }
                  return n;
                }
                var items = document.querySelectorAll('.van-password-input__item');
                var n2 = 0;
                for (var j = 0; j < items.length; j++) {
                  var t = (items[j].textContent || '').replace(/[^0-9]/g, '');
                  if (t.length > 0) n2++;
                }
                return n2;
              }

              function makeTouch(el){
                try {
                  if (window.Touch) {
                    return new Touch({identifier: (Date.now() & 0xffff), target: el, clientX: 50, clientY: 50, radiusX: 2, radiusY: 2, force: 1});
                  }
                } catch(e) {}
                return null;
              }

              function press(el){
                var t = makeTouch(el);
                if (t) {
                  el.dispatchEvent(new TouchEvent('touchstart', {bubbles: true, cancelable: true, touches: [t], targetTouches: [t], changedTouches: [t]}));
                  el.dispatchEvent(new TouchEvent('touchend', {bubbles: true, cancelable: true, touches: [], targetTouches: [], changedTouches: [t]}));
                  return true;
                }
                el.click();
                return true;
              }

              function pressKey(key){
                // 事件可能绑在键体或 wrapper 上：按可见键体（事件冒泡会到达 wrapper）
                if (visible(key)) { press(key); return; }
                var w = key.closest ? key.closest('.van-key__wrapper') : null;
                if (w && visible(w)) { press(w); return; }
                press(key);
              }

              // 盲输：逐键点击，间隔 180ms（签到窗口仅 15 秒，越快越好；180ms 足够 Vant 处理 touch）
              function blindFill(i){
                  if (!current()) return;
                if (i >= code.length) {
                  setTimeout(function(){
                    if (window.__quickSignRun !== run) return;
                    // 详情路由只标记输入完成，最终结果由原生端核对网页正文。
                    if (location.hash.indexOf('#/sign/in/detail') >= 0) { window.__fillDone = true; return; }
                    var n = filledCount();
                    if (n === code.length) { window.__fillDone = true; }
                    else {
                      window.__fillDone = 'fail';
                      window.__fillFail = 'count:' + n + ':' + code.length;
                    }
                  }, 300);
                  return;
                }
                var d = code.charAt(i);
                var key = findKey(d);
                if (!key) {
                  window.__fillDone = 'fail';
                  window.__fillFail = 'no-key:' + d;
                  return;
                }
                if (i === code.length - 1) {
                  // Vant changes the loading toast in place and may remove it between polls.
                  var before = new Map();
                  function messages(visit) {
                    var nodes = document.querySelectorAll('.van-toast, [role="alert"], [role="status"]');
                    for (var j = 0; j < nodes.length; j++) {
                      var node = nodes[j];
                      if (!node.getClientRects().length) continue;
                      var body = node.querySelector('.van-toast__text') || node;
                      visit(node, (body.textContent || '').replace(/\s+/g, '').slice(0, 100));
                    }
                  }
                  messages(function(node, text) { before.set(node, text); });
                  run.lastKey = true;
                  var observer;
                  run.stop = function() {
                    if (observer) observer.disconnect();
                    run.capture = null;
                    before.clear();
                  };
                  run.capture = function() {
                    if (!current()) return run.stop();
                    var next = new Map();
                    messages(function(node, text) {
                      next.set(node, text);
                      if (before.get(node) === text || run.rejected) return;
                      if (/^(签到码(?:不存在|错误|无效)|签到失败)(?:[，,。!！、：:~～]*不要玩我)?[，,。!！~～.]*$/.test(text)) {
                        run.rejected = text;
                      }
                    });
                    before = next;
                    if (run.rejected) run.stop();
                  };
                  if (typeof MutationObserver !== 'undefined' && document.body) {
                    observer = new MutationObserver(run.capture);
                    observer.observe(document.body, {subtree:true, childList:true, characterData:true,
                      attributes:true, attributeFilter:['class','style']});
                    setTimeout(run.stop, 24000);
                  }
                }
                pressKey(key);
                i++;
                setTimeout(function(){ blindFill(i); }, 180);
              }

              // 输入前只清理本次读取到的残留
              function clearAndFill(){
                var cleared = 0;
                function doClear(){
                  if (!current()) return;
                  var n = filledCount();
                  if (n <= 0) { blindFill(0); return; }
                  var del = findDelete();
                  if (!del || cleared >= 4) {
                    window.__fillDone = 'fail';
                    window.__fillFail = 'not-empty';
                    return;
                  }
                  press(del);
                  cleared++;
                  setTimeout(doClear, 150);
                }
                doClear();
              }

              // 先确保键盘显示（Vant 键盘未显示时按键 DOM 不存在）
              function ensureKb(round){
                  if (!current()) return;
                var kb = document.querySelector('.van-number-keyboard');
                var shown = kb && kb.getBoundingClientRect().width > 0 && kb.getBoundingClientRect().height > 0;
                if (shown) { clearAndFill(); return; }
                var item = document.querySelector('.van-password-input__item');
                if (item) { try { item.click(); } catch(e) {} }
                if (round >= 3) { clearAndFill(); return; }
                setTimeout(function(){ ensureKb(round + 1); }, 250);
              }
              setTimeout(function(){ ensureKb(0); }, 100);
            })("$code")
        """.trimIndent()
    }

    /** 查询自动输入结果并复位，返回 ok / fail:原因 / 空（未完成） */
    val JS_CHECK_FILL: String = """
        (function(){
          var d = window.__fillDone;
          var f = window.__fillFail || '';
          window.__fillDone = null;
          window.__fillFail = null;
          window.__fillStep = 0;
          window.__fillRetry = 0;
          if (d === true) return 'ok';
          if (d === 'fail') return 'fail:' + f;
          return '';
        })()
    """.trimIndent()
}
