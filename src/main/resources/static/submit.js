(() => {
  'use strict';

  function showProgress(form, submitter) {
    // A modal dialog hides the rest of the document, including its live regions.
    const dialog = submitter?.closest('dialog');
    const status = dialog ? dialog.querySelector('[data-progress]') :
      document.getElementById(form.id === 'commit-round' ? 'commit-progress' : 'progress');
    const message = status || document.getElementById('submit-progress');
    if (dialog && !status) dialog.append(message);
    message.classList.add('submit-progress');
    message.hidden = false;
    return message;
  }

  document.addEventListener('submit', event => {
    const form = event.target;
    if (form.method !== 'post' || event.defaultPrevented) return;
    if (document.querySelector('form[aria-busy="true"]')) {
      event.preventDefault();
      return;
    }

    // Disable only after native validation and the submitter's name/value have
    // been collected. This also covers buttons outside the form (form="…").
    form.addEventListener('formdata', () => {
      form.setAttribute('aria-busy', 'true');
      const buttons = document.querySelectorAll('button:enabled');
      buttons.forEach(button => { button.disabled = true; });
      const message = showProgress(form, event.submitter);

      // Leave a clean page in the back/forward cache. Keep any original restrictions.
      window.addEventListener('pagehide', () => {
        form.removeAttribute('aria-busy');
        buttons.forEach(button => { button.disabled = false; });
        message.hidden = true;
        message.classList.remove('submit-progress');
        if (message.id === 'submit-progress') document.body.append(message);
      }, {once: true});
    }, {once: true});
  });
})();
