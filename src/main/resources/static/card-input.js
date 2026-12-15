(() => {
  const panel = document.querySelector('[data-image-count]');
  const expected = Number(panel.dataset.imageCount);
  const summary = document.getElementById('summary');
  const months = [...panel.querySelectorAll('.month')];
  const images = [...panel.querySelectorAll('img')];
  const commit = document.querySelector('#commit-round #commit');
  const advance = commit || document.getElementById('advance');
  let sending = false;
  const retry = document.getElementById('retry-images');
  const status = document.getElementById('image-status');
  let restoreFocus = location.hash === '#advance';

  function showCounts() {
    if (!summary) return;
    summary.querySelectorAll('a').forEach(link => link.remove());
    let total = 0;
    for (const month of months) {
      const count = month.querySelectorAll('input:checked:enabled').length;
      total += count;
      const odd = count % 2 === 1;
      month.querySelector('.month-count').textContent = count;
      month.classList.toggle('odd', odd);
      month.querySelector('.correction').hidden = !odd;
      if (odd) {
        const link = document.createElement('a');
        link.href = '#' + month.id;
        link.textContent = month.dataset.month + '月（' + count + '枚）';
        summary.append(link);
      }
    }
    document.getElementById('selected-total').textContent = total;
    document.getElementById('odd-label').textContent = summary.querySelector('a') ? '組が未完成の月' : '月別の不足なし';
  }

  function checkImages() {
    const failed = images.filter(img => img.complete && !img.naturalWidth);
    const loading = images.filter(img => !img.complete);
    retry.hidden = failed.length === 0;
    if (advance) {
      advance.disabled = sending || images.length !== expected || failed.length > 0 || loading.length > 0;
      if (restoreFocus && !advance.disabled) {
        advance.focus();
        restoreFocus = false;
      }
    }
    status.textContent = '';
    if (images.length !== expected) status.textContent = 'E06 札画像をすべて取得できません。画面を再読込してください。';
    if (failed.length) status.textContent += 'E06 画像の読込に失敗しました。再取得してください。' +
        failed.map(img => img.alt).join('、');
    if (loading.length) status.textContent += ' 読込中 ' + loading.map(img => img.alt).join('、');
  }

  for (const img of images) {
    img.addEventListener('load', checkImages);
    img.addEventListener('error', checkImages);
  }
  retry.addEventListener('click', () => {
    for (const img of images) {
      if (img.complete && !img.naturalWidth) img.src = new URL(img.src).pathname + '?retry=' + Date.now();
    }
    checkImages();
  });
  panel.addEventListener('change', showCounts);
  advance?.form.addEventListener('submit', event => {
    if (!commit && event.submitter !== advance) return;
    if (sending) {
      event.preventDefault();
      return;
    }
    checkImages();
    showCounts();
    if (advance.disabled || summary?.querySelector('a')) {
      event.preventDefault();
      if (advance.disabled) retry.focus();
      else summary.focus();
    } else if (commit) {
      sending = true;
      commit.disabled = true;
      const cancel = document.querySelector('form[action$="/cancel-edit"] button');
      if (cancel) cancel.disabled = true;
      document.getElementById('commit-progress').textContent = '保存処理中です。再送せず、応答が途切れた場合は保存状況を確認してください。';
    }
  });
  window.addEventListener('pageshow', () => { showCounts(); checkImages(); });
  showCounts();
  checkImages();
})();
