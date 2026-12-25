(() => {
  const $ = (id) => document.getElementById(id);
  let currentUser = null;
  let activeSessionId = null;
  let conversations = [];
  let countdownTimer = null;
  let authConfig = { turnstileEnabled: false, turnstileSiteKey: '', devMode: true };
  let turnstileWidgetId = null;

  async function api(path, options = {}) {
    const resp = await fetch(path, { credentials: 'same-origin', ...options });
    const data = await resp.json().catch(() => ({ code: resp.status, message: '请求失败' }));
    return { ok: resp.ok, status: resp.status, data };
  }

  function setMsg(id, text, type = '') {
    const el = $(id);
    el.textContent = text || '';
    el.className = 'msg' + (type ? ' ' + type : '') + (id === 'uploadMsg' ? ' small' : '');
  }

  // ---------- 登录 ----------
  function showLoginStep(step) {
    $('loginStep1').classList.toggle('hidden', step !== 1);
    $('loginStep2').classList.toggle('hidden', step !== 2);
    setMsg('loginMsg', '');
  }

  function startCountdown() {
    clearInterval(countdownTimer);
    let sec = 60;
    $('resendBtn').disabled = true;
    $('countdown').textContent = sec;
    countdownTimer = setInterval(() => {
      sec--;
      if (sec <= 0) {
        clearInterval(countdownTimer);
        $('resendBtn').disabled = false;
        $('resendBtn').firstChild.textContent = '重新发送 ';
      } else {
        $('countdown').textContent = sec;
      }
    }, 1000);
  }

  async function sendCode() {
    const email = $('emailInput').value.trim();
    if (!email) return setMsg('loginMsg', '请输入邮箱', 'error');
    const btn = $('sendCodeBtn');
    btn.disabled = true;
    const payload = { email };
    if (authConfig.turnstileEnabled) {
      const token = window.turnstile && turnstileWidgetId !== null
        ? window.turnstile.getResponse(turnstileWidgetId) : null;
      if (!token) return setMsg('loginMsg', '请先完成人机验证', 'error');
      payload.turnstileToken = token;
    }
    const res = await api('/api/auth/send-code', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    btn.disabled = false;
    if (!res.ok) { resetTurnstile(); return setMsg('loginMsg', res.data.message || '发送失败', 'error'); }
    $('sentEmail').textContent = email;
    showLoginStep(2);
    $('codeInput').value = '';
    $('codeInput').focus();
    startCountdown();
  }

  async function verifyCode() {
    const email = $('emailInput').value.trim();
    const code = $('codeInput').value.trim();
    if (!/^\d{6}$/.test(code)) return setMsg('loginMsg', '请输入 6 位验证码', 'error');
    const btn = $('verifyBtn');
    btn.disabled = true;
    const res = await api('/api/auth/verify-code', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email, code })
    });
    btn.disabled = false;
    if (!res.ok) return setMsg('loginMsg', res.data.message || '登录失败', 'error');
    clearInterval(countdownTimer);
    enterApp(res.data.data);
  }

  // ---------- 主界面 ----------
  async function enterApp(user) {
    currentUser = user;
    $('loginView').classList.add('hidden');
    $('appView').classList.remove('hidden');
    $('userEmail').textContent = user.email;
    const isAdmin = user.role === 'ROLE_ADMIN';
    $('userRole').textContent = isAdmin ? '管理员' : '普通用户';
    $('userRole').className = 'user-role' + (isAdmin ? ' admin' : '');
    $('userAvatar').textContent = (user.email[0] || 'U').toUpperCase();
    $('sideTabs').classList.toggle('hidden', !isAdmin);
    switchSideTab('chats');
    updateQuota(user);
    if (isAdmin) loadDocuments();
    await loadConversations();
    if (conversations.length) await selectConversation(conversations[0].id);
    else { activeSessionId = null; $('messages').innerHTML = welcomeHtml(); }
    closeSidebar();
    $('questionInput').focus();
  }

  function updateQuota(user) {
    if (user.unlimitedQuota) {
      $('quotaFill').style.width = '100%';
      $('quotaFill').classList.remove('low');
      $('quotaText').textContent = '不限次数（管理员）';
      return;
    }
    const remaining = user.quotaRemaining;
    const limit = user.quotaLimit ?? (user.quotaUsed + remaining);
    const pct = limit > 0 ? Math.max(0, Math.min(100, remaining / limit * 100)) : 0;
    $('quotaFill').style.width = pct + '%';
    $('quotaFill').classList.toggle('low', pct < 20);
    $('quotaText').textContent = `剩余 ${remaining} / ${limit} 次`;
  }

  async function refreshMe() {
    const res = await api('/api/auth/me');
    if (!res.ok) return logout(true);
    currentUser = res.data.data;
    updateQuota(currentUser);
  }

  function logout(silent = false) {
    if (!silent) api('/api/auth/logout', { method: 'POST' });
    currentUser = null;
    activeSessionId = null;
    conversations = [];
    $('convList').innerHTML = '';
    $('appView').classList.add('hidden');
    $('loginView').classList.remove('hidden');
    showLoginStep(1);
    $('messages').innerHTML = welcomeHtml();
  }

  // ---------- 聊天 ----------
  function welcomeHtml() {
    return `<div class="welcome">
      <div class="welcome-icon">✦</div>
      <h2>有什么可以帮您？</h2>
      <p>输入与知识库相关的问题开始对话</p>
    </div>`;
  }

  function escapeHtml(s) {
    return s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  }

  // 轻量 Markdown：**加粗**、`代码`、换行
  function renderMarkdown(text) {
    return escapeHtml(text)
      .replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
      .replace(/`([^`]+)`/g, '<code>$1</code>');
  }

  function appendMessage(role, content, loading = false) {
    const welcome = $('messages').querySelector('.welcome');
    if (welcome) welcome.remove();
    const row = document.createElement('div');
    row.className = 'msg-row ' + role;
    row.innerHTML = `
      <div class="msg-avatar">${role === 'user' ? 'U' : '✦'}</div>
      <div class="bubble${loading ? ' loading dots' : ''}">${loading ? '思考中' : renderMarkdown(content)}</div>`;
    $('messages').appendChild(row);
    $('chatArea').scrollTop = $('chatArea').scrollHeight;
    return row;
  }

  async function sendQuestion() {
    const input = $('questionInput');
    const question = input.value.trim();
    if (!question || $('sendBtn').disabled) return;
    input.value = '';
    input.style.height = 'auto';
    appendMessage('user', question);
    const placeholder = appendMessage('assistant', '', true);
    $('sendBtn').disabled = true;

    const payload = { question };
    if (activeSessionId) payload.sessionId = activeSessionId;
    const res = await api('/api/v1/chat', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    $('sendBtn').disabled = false;
    if (res.status === 401) return logout();
    const bubble = placeholder.querySelector('.bubble');
    bubble.classList.remove('loading', 'dots');
    bubble.innerHTML = res.ok
      ? renderMarkdown(res.data.data.answer)
      : escapeHtml(res.data.message || '出错了，请稍后重试');
    $('chatArea').scrollTop = $('chatArea').scrollHeight;
    if (res.ok) {
      activeSessionId = res.data.data.sessionId;
      loadConversations();
    }
    refreshMe();
  }

  // ---------- 多会话管理 ----------
  async function loadConversations() {
    const res = await api('/api/v1/conversations');
    if (res.status === 401) return logout();
    if (!res.ok) return;
    conversations = res.data.data || [];
    renderConversations();
  }

  function renderConversations() {
    $('convList').innerHTML = conversations.length
      ? conversations.map(c => `<div class="conv-item${c.id === activeSessionId ? ' active' : ''}" data-id="${escapeHtml(c.id)}">
           <span class="conv-title" title="${escapeHtml(c.title)}">${escapeHtml(c.title)}</span>
           <button class="conv-del" title="删除对话" data-id="${escapeHtml(c.id)}">✕</button>
         </div>`).join('')
      : '<div class="conv-empty">暂无对话，点上方新建</div>';
    $('convList').querySelectorAll('.conv-item').forEach(el => {
      el.onclick = () => selectConversation(el.dataset.id);
    });
    $('convList').querySelectorAll('.conv-del').forEach(btn => {
      btn.onclick = e => { e.stopPropagation(); deleteConversation(btn.dataset.id); };
    });
  }

  async function selectConversation(id) {
    const res = await api('/api/v1/conversations/' + encodeURIComponent(id) + '/messages');
    if (res.status === 401) return logout();
    if (!res.ok) { loadConversations(); return; }
    activeSessionId = id;
    const msgs = res.data.data || [];
    $('messages').innerHTML = msgs.length ? '' : welcomeHtml();
    msgs.forEach(m => appendMessage(m.role, m.content));
    renderConversations();
    switchSideTab('chats');
    closeSidebar();
  }

  async function newConversation() {
    const res = await api('/api/v1/conversations', { method: 'POST' });
    if (res.status === 401) return logout();
    if (!res.ok) return;
    activeSessionId = res.data.data.id;
    $('messages').innerHTML = welcomeHtml();
    await loadConversations();
    switchSideTab('chats');
    closeSidebar();
    $('questionInput').focus();
  }

  async function deleteConversation(id) {
    if (!confirm('确定删除这个对话？')) return;
    const res = await api('/api/v1/conversations/' + encodeURIComponent(id), { method: 'DELETE' });
    if (res.status === 401) return logout();
    if (!res.ok) return;
    if (activeSessionId === id) {
      activeSessionId = null;
      $('messages').innerHTML = welcomeHtml();
    }
    await loadConversations();
  }

  // ---------- 文档管理（管理员） ----------
  async function loadDocuments() {
    const res = await api('/api/v1/documents');
    if (!res.ok) return;
    const docs = res.data.data || [];
    $('docList').innerHTML = docs.length
      ? docs.map(d => `<div class="doc-item">
           <span class="doc-name" title="${escapeHtml(d.filename)}">${escapeHtml(d.filename)}</span>
           <span class="doc-chunks">${d.chunkCount}块</span>
           <button class="doc-del" title="删除" data-id="${d.docId}">✕</button>
         </div>`).join('')
      : '<div class="doc-empty">暂无文档</div>';
    $('docList').querySelectorAll('.doc-del').forEach(btn => {
      btn.onclick = () => deleteDocument(btn.dataset.id);
    });
  }

  function uploadFile(file) {
    if (!file) return;
    setMsg('uploadMsg', '');
    $('uploadProgress').classList.remove('hidden');
    $('progressFill').style.width = '0%';
    $('progressText').textContent = '上传中 0%';

    const form = new FormData();
    form.append('file', file);
    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/api/v1/documents/upload');
    xhr.withCredentials = true;

    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable) {
        const pct = Math.round(e.loaded / e.total * 100);
        $('progressFill').style.width = pct + '%';
        $('progressText').textContent = pct < 100 ? `上传中 ${pct}%` : '上传完成，正在解析入库…';
      }
    };
    xhr.onload = () => {
      $('fileInput').value = '';
      let data = {};
      try { data = JSON.parse(xhr.responseText); } catch (_) {}
      if (xhr.status === 401) return logout();
      if (xhr.status < 200 || xhr.status >= 300) {
        $('progressFill').style.width = '100%';
        $('progressText').textContent = '';
        return setMsg('uploadMsg', data.message || '上传失败', 'error');
      }
      $('progressFill').style.width = '100%';
      $('progressText').textContent = '';
      setMsg('uploadMsg', data.data.dedup ? '文档已存在，跳过重复入库' : `已入库 ${data.data.chunks} 块`, 'ok');
      loadDocuments();
      closeSidebar();
    };
    xhr.onerror = () => {
      $('fileInput').value = '';
      $('progressText').textContent = '';
      setMsg('uploadMsg', '网络错误，上传失败', 'error');
    };
    xhr.send(form);
  }

  async function deleteDocument(docId) {
    if (!confirm('确定删除该文档及其向量数据？')) return;
    const res = await api('/api/v1/documents/' + encodeURIComponent(docId), { method: 'DELETE' });
    if (!res.ok) return setMsg('uploadMsg', res.data.message || '删除失败', 'error');
    setMsg('uploadMsg', '已删除', 'ok');
    loadDocuments();
  }

  // ---------- 侧栏标签（管理员切换对话 / 知识库） ----------
  function switchSideTab(tab) {
    document.querySelectorAll('.side-tab').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.tab === tab);
    });
    $('tabChats').classList.toggle('hidden', tab !== 'chats');
    $('tabDocs').classList.toggle('hidden', tab !== 'docs');
  }

  // ---------- 侧栏抽屉（小屏） ----------
  function openSidebar() {
    $('sidebar').classList.add('open');
    $('sidebarOverlay').classList.add('show');
  }
  function closeSidebar() {
    $('sidebar').classList.remove('open');
    $('sidebarOverlay').classList.remove('show');
  }

  // ---------- 事件绑定 ----------
  $('menuBtn').onclick = openSidebar;
  $('closeSidebarBtn').onclick = closeSidebar;
  $('sidebarOverlay').onclick = closeSidebar;
  $('newChatBtn').onclick = newConversation;
  $('sendCodeBtn').onclick = sendCode;
  $('verifyBtn').onclick = verifyCode;
  $('resendBtn').onclick = sendCode;
  $('backBtn').onclick = () => showLoginStep(1);
  $('codeInput').onkeydown = e => { if (e.key === 'Enter') verifyCode(); };
  $('emailInput').onkeydown = e => { if (e.key === 'Enter') sendCode(); };
  $('sendBtn').onclick = sendQuestion;
  $('questionInput').onkeydown = e => {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); sendQuestion(); }
  };
  $('questionInput').oninput = e => {
    e.target.style.height = 'auto';
    e.target.style.height = Math.min(e.target.scrollHeight, 140) + 'px';
  };
  $('logoutBtn').onclick = () => logout();
  $('fileInput').onchange = e => uploadFile(e.target.files[0]);
  document.querySelectorAll('.side-tab').forEach(btn => {
    btn.onclick = () => switchSideTab(btn.dataset.tab);
  });

  // ---------- Turnstile ----------
  function initTurnstile() {
    if (!authConfig.turnstileEnabled || !authConfig.turnstileSiteKey) return;
    $('turnstileBox').classList.remove('hidden');
    const render = () => {
      if (!window.turnstile || turnstileWidgetId !== null) return;
      turnstileWidgetId = window.turnstile.render('#turnstileBox', {
        sitekey: authConfig.turnstileSiteKey,
        theme: 'light'
      });
    };
    if (window.turnstile) return render();
    const script = document.createElement('script');
    script.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
    script.async = true;
    script.onload = render;
    document.head.appendChild(script);
  }

  function resetTurnstile() {
    if (turnstileWidgetId !== null && window.turnstile) {
      window.turnstile.reset(turnstileWidgetId);
    }
  }

  // ---------- 初始化 ----------
  (async () => {
    const cfg = await api('/api/auth/config');
    if (cfg.ok) authConfig = cfg.data.data;
    initTurnstile();
    const res = await api('/api/auth/me');
    if (res.ok) enterApp(res.data.data);
    else showLoginStep(1);
  })();
})();
