(() => {
  const form = document.getElementById('selection');
  const summary = document.getElementById('summary');
  const months = [...form.querySelectorAll('.month')];
  const images = [...form.querySelectorAll('.card img')];
  const advance = document.getElementById('advance');
  const retry = document.getElementById('retry-images');
  const status = document.getElementById('image-status');

  function showCounts() {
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
    advance.disabled = images.length !== 48 || failed.length > 0 || loading.length > 0;
    status.textContent = '';
    if (images.length !== 48) status.textContent = '全48枚を取得できません。画面を再読込してください。';
    if (failed.length) status.textContent += '画像の読込に失敗しました。再取得してください。' +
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
  form.addEventListener('change', showCounts);
  form.addEventListener('submit', event => {
    if (event.submitter !== advance) return;
    checkImages();
    showCounts();
    if (advance.disabled || summary.querySelector('a')) {
      event.preventDefault();
      summary.focus();
    }
  });
  window.addEventListener('pageshow', () => { showCounts(); checkImages(); });
  showCounts();
  checkImages();
})();
