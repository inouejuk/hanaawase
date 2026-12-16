'use strict';
const form = document.querySelector('#setup');
const toggle = document.querySelector('#includeInactive');
const seats = document.querySelector('#seats');
const selected = Array.from(document.querySelectorAll('#seats [name=selected]'), field => field.value);
const people = new Map();
const initialSelection = selected.join(',');
const initialRounds = form?.elements.totalRounds.value;

function render() {
  document.querySelectorAll('.player-row').forEach(row => {
    const {id, name, active} = row.dataset;
    people.set(id, {name, active: active === 'true'});
    const pick = row.querySelector('.select-player');
    if (pick) {
      pick.disabled = !form || selected.includes(id) || selected.length >= 3;
      pick.textContent = selected.includes(id) ? '選択済み' : '参加者に選ぶ';
    }
  });
  if (!form) return;
  document.querySelector('#selected-count').textContent = selected.length + '／3人';
  seats.replaceChildren();
  for (const [index, seat] of ['A', 'B', 'C'].entries()) {
    const line = document.createElement('p');
    const id = selected[index];
    const person = people.get(id);
    line.textContent = seat + '　' + (id ? (person?.name || '') + '（#' + id + '）' + (person?.active ? '' : ' 使用不可') : '未選択');
    if (id) {
      const remove = document.createElement('button');
      remove.type = 'button';
      remove.textContent = '選択を外す';
      remove.addEventListener('click', () => { selected.splice(index, 1); render(); });
      const field = document.createElement('input');
      field.type = 'hidden';
      field.name = 'selected';
      field.value = id;
      line.append(remove, field);
    }
    seats.append(line);
  }
  document.querySelector('#start-game').disabled = selected.length !== 3 || selected.some(id => !people.get(id)?.active);
}
document.addEventListener('click', event => {
  if (!event.target.matches('.select-player') || !form) return;
  const id = event.target.closest('.player-row').dataset.id;
  if (selected.length < 3 && !selected.includes(id)) selected.push(id);
  render();
});
toggle?.addEventListener('change', async () => {
  const message = document.querySelector('#list-message');
  toggle.disabled = true;
  try {
    const result = await fetch('/?listOnly=true&includeInactive=' + toggle.checked);
    if (!result.ok) throw new Error();
    const fragment = new DOMParser().parseFromString(await result.text(), 'text/html').querySelector('#players');
    if (!fragment) throw new Error();
    document.querySelector('#players').replaceWith(fragment);
    // An active-only response can reveal that a previously selected person is no longer available.
    for (const person of people.values()) person.active = false;
    if (form) form.elements.includeInactive.value = String(toggle.checked);
    render();
    message.textContent = '';
  } catch {
    toggle.checked = !toggle.checked;
    message.textContent = '一覧を取得できませんでした。もう一度表示を切り替えてください。';
  } finally {
    toggle.disabled = false;
  }
});
render();

// Keep unsubmitted choices only in the current tab's DOM during a stats visit.
// Do not persist them, put them in the URL, or submit a setup command for a read.
if (form) {
  const setup = form.closest('main');
  const title = document.title;
  const message = document.querySelector('#list-message');
  let origin;
  document.addEventListener('click', async event => {
    const link = event.target.closest('a');
    if (!link || event.button || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    if (origin && link.pathname === '/') {
      event.preventDefault();
      history.back();
      return;
    }
    if (origin && link.getAttribute('href').startsWith('#')) {
      event.preventDefault();
      const section = document.getElementById(link.hash.slice(1));
      section.tabIndex = -1;
      section.focus();
      section.scrollIntoView();
      return;
    }
    if (!link.matches('.stats-link') ||
        (initialSelection === selected.join(',') && initialRounds === form.elements.totalRounds.value)) return;
    event.preventDefault();
    if (setup.inert || toggle.disabled) return;
    setup.inert = true;
    try {
      const response = await fetch(link.href);
      const stats = new DOMParser().parseFromString(await response.text(), 'text/html');
      const main = stats.querySelector('main.player-stats');
      if (!response.ok || !main) throw new Error();
      history.pushState(null, '', link.href);
      origin = link;
      setup.replaceWith(main);
      document.title = stats.title;
      main.tabIndex = -1;
      main.focus();
      window.scrollTo(0, 0);
    } catch {
      message.textContent = '個人成績を取得できませんでした。入力を保持しています。起動状態を確認し、もう一度お試しください。';
    } finally {
      setup.inert = false;
    }
  });
  window.addEventListener('popstate', async () => {
    if (!origin) {
      if (location.pathname !== '/') location.reload();
      return;
    }
    // A different tab may have ended the session or changed the setup in the meantime.
    if (location.pathname !== '/') return;
    const back = document.querySelector('#stats-back').href;
    const main = document.querySelector('main');
    main.inert = true;
    try {
      const response = await fetch(back);
      if (!response.ok) throw new Error();
      const fresh = new DOMParser().parseFromString(await response.text(), 'text/html');
      const next = fresh.querySelector('#setup');
      if (!next || ['setupId', 'revision', 'generation', 'bootId'].some(
          key => form.elements[key].value !== next.elements[key].value)) {
        location.replace(back);
        return;
      }
      main.replaceWith(setup);
      document.title = title;
      message.textContent = '';
      origin.focus();
      origin = null;
    } catch {
      // A failed read gives no information about the validity of the setup.
      history.pushState(null, '', origin.href);
      main.inert = false;
      const retry = document.querySelector('#stats-back');
      const warning = document.createElement('p');
      warning.id = 'return-error';
      warning.className = 'notice error';
      warning.setAttribute('role', 'alert');
      warning.textContent = '一覧を取得できませんでした。選択は保持しています。もう一度「プレイヤー一覧へ戻る」を押してください。';
      document.querySelector('#return-error')?.remove();
      retry.closest('nav').before(warning);
      retry.focus();
    }
  });
}

for (const confirmation of document.querySelectorAll('form[data-operation]')) {
  confirmation.addEventListener('submit', () => {
    confirmation.setAttribute('aria-busy', 'true');
    const dialog = confirmation.closest('dialog');
    const scope = confirmation.closest('.substitution') || confirmation;
    scope.querySelectorAll('button').forEach(button => { button.disabled = true; });
    const progress = dialog?.querySelector('[data-progress]') || document.querySelector('#progress');
    progress.hidden = false;
  });
}
