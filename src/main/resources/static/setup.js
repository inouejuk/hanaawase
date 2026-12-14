'use strict';
const form = document.querySelector('#setup');
const toggle = document.querySelector('#includeInactive');
const seats = document.querySelector('#seats');
const selected = Array.from(document.querySelectorAll('#seats [name=selected]'), field => field.value);
const people = new Map();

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
