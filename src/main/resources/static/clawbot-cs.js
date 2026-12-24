(function () {
  'use strict';

  var cfg = window.__clawbotCs;
  if (!cfg || !cfg.api) return;

  var POLL_MS = 3000;
  var state = { open: false, busy: false, timer: null, nextSeq: 0, seen: {}, session: null, ready: false };
  // Which shape the contact row currently has. Polling must never rebuild the row while the
  // visitor is typing in it, or the DOM node (and the caret) gets thrown away every few seconds.
  var emailMode = null;
  var ui = null;

  var MESSAGES = {
    CS_DISABLED: '客服功能暂未开启。',
    CS_GUEST_DISABLED: '请先登录后再咨询。',
    CS_SESSION_REQUIRED: '会话已失效，请关闭后重新打开。',
    CS_TEXT_INVALID: '内容为空或超出字数上限。',
    CS_CLIENT_ID_INVALID: '请求标识异常，请重试。',
    CS_EMAIL_INVALID: '邮箱格式不正确。',
    CS_EMAIL_DISABLED: '站点未开启邮箱通知。',
    INVALID_PAGINATION: '请求参数异常，请刷新页面。'
  };

  function h(tag, cls, text) {
    var node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text != null) node.textContent = text;
    return node;
  }

  function uuid() {
    if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
    var bytes = new Uint8Array(16);
    (window.crypto || window.msCrypto).getRandomValues(bytes);
    return Array.prototype.map
      .call(bytes, function (b) {
        return ('0' + b.toString(16)).slice(-2);
      })
      .join('');
  }

  function codeOf(raw) {
    if (!raw) return '';
    try {
      var body = JSON.parse(raw);
      return body.detail || body.title || '';
    } catch (e) {
      return '';
    }
  }

  function describe(err) {
    var code = (err && err.message ? err.message : '').trim();
    return MESSAGES[code] || '网络异常，请稍后重试。';
  }

  function request(method, path, body) {
    var options = { method: method, credentials: 'same-origin', headers: { Accept: 'application/json' } };
    if (body) {
      options.headers['Content-Type'] = 'application/json';
      options.body = JSON.stringify(body);
    }
    return fetch(cfg.api + path, options).then(function (res) {
      if (res.status === 204) return null;
      if (!res.ok) {
        return res.text().then(function (raw) {
          throw new Error(codeOf(raw) || 'HTTP_' + res.status);
        });
      }
      return res.json();
    });
  }

  function setStatus(text) {
    if (ui) ui.status.textContent = text || '';
  }

  function hint(text, cls) {
    var node = h('div', 'clawbot-cs__hint' + (cls ? ' ' + cls : ''), text);
    ui.list.appendChild(node);
    return node;
  }

  function nearBottom() {
    return ui.list.scrollHeight - ui.list.scrollTop - ui.list.clientHeight < 48;
  }

  function bubble(message, stick) {
    var mine = message.role === 'VISITOR';
    var node = h('div', 'clawbot-cs__msg clawbot-cs__msg--' + (mine ? 'visitor' : 'agent'), message.text);
    if (message.state === 'FORWARD_FAILED') node.classList.add('clawbot-cs__msg--failed');
    ui.list.appendChild(node);
    // A reply that lands while the visitor is reading history must not yank the viewport.
    if (stick) ui.list.scrollTop = ui.list.scrollHeight;
    return node;
  }

  function append(message, forceStick) {
    var seq = message.seq;
    if (seq != null) {
      if (state.seen[seq]) return null;
      state.seen[seq] = true;
      if (seq > state.nextSeq) state.nextSeq = seq;
    }
    return bubble(message, forceStick || nearBottom());
  }

  function sessionChanged(session) {
    var current = state.session;
    if (!current) return true;
    return (
      current.state !== session.state ||
      current.hasEmail !== session.hasEmail ||
      current.reachable !== session.reachable ||
      current.emailAllowed !== session.emailAllowed ||
      current.agentName !== session.agentName
    );
  }

  function applySession(session) {
    if (!session) return;
    if (!sessionChanged(session)) {
      state.session = session;
      return;
    }
    state.session = session;
    if (!state.ready) {
      state.ready = true;
      ui.title.textContent = session.agentName || cfg.label;
      if (session.welcome) hint(session.welcome);
      if (session.offlineNotice) hint(session.offlineNotice);
      if (session.reachable === false) hint('客服微信暂未连接，消息会先记录。');
    }
    renderEmail(session);
  }

  function saveEmail(value) {
    emailMode = 'saving';
    request('POST', '/csContact', { email: value })
      .then(function (session) {
        emailMode = null;
        applySession(session);
        setStatus(value && value.trim() ? '已保存邮箱' : '已移除邮箱');
      })
      .catch(function (err) {
        emailMode = 'input';
        setStatus(describe(err));
      });
  }

  function renderEmail(session) {
    if (!ui || !ui.email) return;
    // Editing or saving must survive every poll tick.
    if (emailMode === 'input' || emailMode === 'saving') return;
    var mode = session.emailAllowed === false ? 'off' : session.hasEmail ? 'set' : 'link';
    if (mode === emailMode) return;
    emailMode = mode;

    var box = ui.email;
    box.textContent = '';
    if (mode === 'off') return;
    if (mode === 'set') {
      box.appendChild(h('span', 'clawbot-cs__email-note', '已设置邮箱，客服回复后会邮件通知'));
      var clear = h('button', 'clawbot-cs__email-link', '移除');
      clear.type = 'button';
      clear.addEventListener('click', function () {
        saveEmail('');
      });
      box.appendChild(clear);
      return;
    }
    var link = h('button', 'clawbot-cs__email-link', '留邮箱，客服回复时邮件通知');
    link.type = 'button';
    link.addEventListener('click', function () {
      emailMode = 'input';
      box.textContent = '';
      var field = h('input', 'clawbot-cs__email-input');
      field.type = 'email';
      field.placeholder = '你的邮箱，可留空跳过';
      var save = h('button', 'clawbot-cs__email-save', '保存');
      save.type = 'button';
      save.addEventListener('click', function () {
        saveEmail(field.value);
      });
      save.disabled = false;
      field.addEventListener('keydown', function (event) {
        if (event.key === 'Enter') {
          event.preventDefault();
          saveEmail(field.value);
        }
      });
      box.appendChild(field);
      box.appendChild(save);
      field.focus();
    });
    box.appendChild(link);
  }

  function load() {
    if (!state.session) return Promise.resolve();
    return request('GET', '/csMessages?afterSeq=' + state.nextSeq + '&limit=100')
      .then(function (res) {
        if (!res) return;
        if (res.session) applySession(res.session);
        (res.messages || []).forEach(function (message) {
          append(message, false);
        });
      })
      .catch(function (err) {
        if (err.message === 'CS_SESSION_REQUIRED') {
          state.session = null;
          state.ready = false;
          boot();
          return;
        }
        setStatus(describe(err));
      });
  }

  function boot() {
    if (state.session) return Promise.resolve();
    setStatus('连接中…');
    return request('POST', '/csSessions', { entryUrl: location.pathname })
      .then(function (res) {
        applySession(res);
        setStatus('');
        return load();
      })
      .catch(function (err) {
        setStatus(describe(err));
      });
  }

  function send() {
    if (!ui || state.busy) return;
    var text = ui.input.value.trim();
    if (!text) return;
    if (cfg.maxChars && text.length > cfg.maxChars) {
      setStatus('最多 ' + cfg.maxChars + ' 字。');
      return;
    }
    state.busy = true;
    ui.send.disabled = true;
    var pending = append({ seq: 'p' + Date.now(), role: 'VISITOR', text: text, state: 'PENDING' }, true);
    request('POST', '/csMessages', { text: text, clientMessageId: uuid() })
      .then(function (res) {
        if (pending && pending.parentNode) pending.parentNode.removeChild(pending);
        append(res, true);
        ui.input.value = '';
        setStatus(res.reachable === false ? '已记录，客服微信暂未连接' : '');
      })
      .catch(function (err) {
        if (pending) pending.classList.add('clawbot-cs__msg--failed');
        setStatus(describe(err));
      })
      .then(function () {
        state.busy = false;
        ui.send.disabled = false;
      });
  }

  function startPolling() {
    stopPolling();
    state.timer = window.setInterval(function () {
      if (!state.open || document.hidden) return;
      if (!ui || !ui.root.isConnected) return rebuild();
      load();
    }, POLL_MS);
  }

  function stopPolling() {
    if (state.timer) window.clearInterval(state.timer);
    state.timer = null;
  }

  function open() {
    if (!ui) return;
    ui.root.classList.add('clawbot-cs--open');
    ui.launcher.setAttribute('aria-expanded', 'true');
    state.open = true;
    ui.input.focus();
    boot().then(function () {
      ui.list.scrollTop = ui.list.scrollHeight;
    });
    startPolling();
  }

  function close() {
    if (!ui) return;
    ui.root.classList.remove('clawbot-cs--open');
    ui.launcher.setAttribute('aria-expanded', 'false');
    state.open = false;
    stopPolling();
    ui.launcher.focus();
  }

  function build(root) {
    root.textContent = '';
    // The side class is rendered by the server; re-adding it here would override a left placement.
    if (cfg.color) root.style.setProperty('--clawbot-accent', cfg.color);

    var launcher = h('button', 'clawbot-cs__launcher');
    launcher.type = 'button';
    launcher.setAttribute('aria-expanded', 'false');
    launcher.setAttribute('aria-label', cfg.label);
    launcher.appendChild(h('span', null, '💬'));
    launcher.appendChild(h('span', null, cfg.label));
    launcher.addEventListener('click', function () {
      if (state.open) close();
      else open();
    });

    var panel = h('div', 'clawbot-cs__panel');
    panel.setAttribute('role', 'dialog');
    panel.setAttribute('aria-modal', 'false');
    panel.setAttribute('aria-label', cfg.label);

    var head = h('div', 'clawbot-cs__head');
    var title = h('span', 'clawbot-cs__title', cfg.label);
    var closer = h('button', 'clawbot-cs__close', '×');
    closer.type = 'button';
    closer.setAttribute('aria-label', '关闭');
    closer.addEventListener('click', close);
    head.appendChild(title);
    head.appendChild(closer);

    var list = h('div', 'clawbot-cs__list');
    list.setAttribute('role', 'log');
    list.setAttribute('aria-live', 'polite');

    var foot = h('div', 'clawbot-cs__foot');
    var email = h('div', 'clawbot-cs__email');
    var input = h('textarea', 'clawbot-cs__input');
    input.setAttribute('placeholder', '请输入你想咨询的内容…');
    input.setAttribute('rows', '3');
    input.addEventListener('keydown', function (event) {
      if ((event.metaKey || event.ctrlKey) && event.key === 'Enter') {
        event.preventDefault();
        send();
      }
    });

    var actions = h('div', 'clawbot-cs__actions');
    var status = h('span', 'clawbot-cs__status');
    var sendBtn = h('button', 'clawbot-cs__send', '发送');
    sendBtn.type = 'button';
    sendBtn.addEventListener('click', send);
    actions.appendChild(status);
    actions.appendChild(sendBtn);

    foot.appendChild(email);
    foot.appendChild(input);
    foot.appendChild(actions);
    panel.appendChild(head);
    panel.appendChild(list);
    panel.appendChild(foot);

    root.appendChild(panel);
    root.appendChild(launcher);

    ui = {
      root: root,
      launcher: launcher,
      panel: panel,
      title: title,
      list: list,
      input: input,
      send: sendBtn,
      email: email,
      status: status
    };

    panel.addEventListener('keydown', function (event) {
      if (event.key === 'Escape') close();
    });
    emailMode = null;
    state.ready = false;
    state.session = null;
    state.nextSeq = 0;
    state.seen = {};
  }

  function rebuild() {
    var root = document.getElementById('clawbot-cs');
    if (!root) return;
    build(root);
    if (state.open) open();
  }

  function ensure() {
    var root = document.getElementById('clawbot-cs');
    if (!root) return;
    if (ui && ui.root === root && root.firstChild) return;
    build(root);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', ensure);
  } else {
    ensure();
  }
  ['pjax:complete', 'pjax:end', 'turbo:load'].forEach(function (name) {
    document.addEventListener(name, function () {
      window.setTimeout(ensure, 0);
    });
  });
  window.addEventListener('pageshow', ensure);
})();
