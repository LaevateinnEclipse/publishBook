/* ghost.js — тема, горячие клавиши, палитра команд, подтверждения. Без inline-скриптов (строгий CSP). */
(() => {
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const root = document.documentElement;

  // ----- тема: применяется сразу, для вошедшего пользователя сохраняется на сервере -----
  const csrf = () => ({ token: $('meta[name=_csrf]')?.content });
  const applyTheme = t => { root.dataset.theme = t; try { localStorage.setItem('ghost-theme', t); } catch (e) {} document.dispatchEvent(new Event('ghost-theme')); };
  if (!$('.toc')) { try { const t = localStorage.getItem('ghost-theme'); if (t) root.dataset.theme = t; } catch (e) {} }
  $('#themeBtn')?.addEventListener('click', () => {
    const next = root.dataset.theme === 'dark' ? 'light' : 'dark';
    applyTheme(next);
    const body = new URLSearchParams({ theme: next });
    fetch('/profile/theme', { method: 'POST', headers: { 'X-CSRF-TOKEN': csrf().token || '', 'Content-Type': 'application/x-www-form-urlencoded' }, body });
  });

  // ----- подтверждение опасных действий -----
  document.addEventListener('submit', e => {
    const m = e.target.dataset?.confirm;
    if (m && !window.confirm(m)) e.preventDefault();
  });

  document.addEventListener('change', e => { if (e.target.matches('[data-autosubmit]')) e.target.form.requestSubmit(); });

  // ----- справка (?) и палитра (Ctrl+K) -----
  const help = $('#help'), pal = $('#palette'), pq = $('#pq'), pl = $('#pl');
  let items = [], idx = 0;
  const links = () => $$('.toc a').map(a => ({ t: a.querySelector('span').textContent, h: a.getAttribute('href') }));
  const renderPal = () => {
    const q = pq.value.trim().toLowerCase();
    items = links().filter(l => l.t.toLowerCase().includes(q));
    idx = Math.min(idx, Math.max(items.length - 1, 0));
    pl.innerHTML = '';
    items.forEach((l, i) => { const li = document.createElement('li'); li.textContent = l.t; if (i === idx) li.className = 'on'; li.onclick = () => (location.href = l.h); pl.append(li); });
    if (!items.length) pl.innerHTML = '<li class="muted">Ничего не найдено</li>';
  };
  const openPal = () => { if (!pal) return; pq.value = ''; idx = 0; renderPal(); pal.showModal(); pq.focus(); };
  pq?.addEventListener('input', () => { idx = 0; renderPal(); });
  pq?.addEventListener('keydown', e => {
    if (e.key === 'ArrowDown') { idx = Math.min(idx + 1, items.length - 1); renderPal(); e.preventDefault(); }
    if (e.key === 'ArrowUp') { idx = Math.max(idx - 1, 0); renderPal(); e.preventDefault(); }
    if (e.key === 'Enter' && items[idx]) location.href = items[idx].h;
  });

  // ----- реестр: выбор строки стрелками -----
  const rows = () => $$('tr[data-href]');
  const select = i => { const r = rows(); if (!r.length) return; r.forEach(x => x.classList.remove('sel')); const n = Math.max(0, Math.min(i, r.length - 1)); r[n].classList.add('sel'); r[n].scrollIntoView({ block: 'nearest' }); };
  document.addEventListener('click', e => {
    const tr = e.target.closest('tr[data-href]');
    if (!tr) return;
    if (e.target.closest('a,button,form,input,select')) { rows().forEach(x => x.classList.remove('sel')); tr.classList.add('sel'); return; }
    select(rows().indexOf(tr));
  });

  document.addEventListener('keydown', e => {
    const mod = e.ctrlKey || e.metaKey, k = e.key.toLowerCase();
    const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName) || e.target.isContentEditable;
    if (mod && k === 'k') { e.preventDefault(); openPal(); return; }               // Ctrl+K — поиск/команды
    if (mod && k === 's') { const f = $('form[data-save]'); if (f) { e.preventDefault(); f.requestSubmit(); } return; }  // Ctrl+S — сохранить
    if (mod && k === 'o') { const r = $('tr.sel[data-href]') || $('[data-open]'); if (r) { e.preventDefault(); location.href = r.dataset.href || r.dataset.open; } return; } // Ctrl+O — открыть
    if (mod && k === 'e') { const b = $('[data-export]'); if (b) { e.preventDefault(); b.click(); } return; }  // Ctrl+E — экспорт (бухгалтерия)
    if (typing || mod || e.altKey) return;
    if (e.key === '?') { help?.showModal(); return; }                               // ? — справка
    if (e.key === 'ArrowDown' && rows().length) { e.preventDefault(); select(rows().findIndex(r => r.classList.contains('sel')) + 1); return; }
    if (e.key === 'ArrowUp' && rows().length) { e.preventDefault(); select(Math.max(rows().findIndex(r => r.classList.contains('sel')) - 1, 0)); return; }
    // A / D / V …: кнопки с data-hotkey (в реестре — только в выбранной строке)
    const el = $$('[data-hotkey]').find(x => x.dataset.hotkey.toLowerCase() === k && (!x.closest('tr[data-href]') || x.closest('tr').classList.contains('sel')));
    if (el) { e.preventDefault(); el.click(); }
  });

  // строка реестра открывается по двойному клику
  document.addEventListener('dblclick', e => { const tr = e.target.closest('tr[data-href]'); if (tr && !e.target.closest('a,button')) location.href = tr.dataset.href; });
})();
