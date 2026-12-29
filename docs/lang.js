// Remembers the language chosen with the switch at the top. On a first visit, a browser set to
// Arabic opens the Arabic page.
(function () {
  var ar = document.documentElement.lang === 'ar';
  var other = { 'index.html': 'index-ar.html', '': 'index-ar.html', 'privacy.html': 'privacy-ar.html', 'delete-account.html': 'delete-account-ar.html', 'terms.html': 'terms-ar.html' };
  var page = location.pathname.split('/').pop();
  var saved = null;
  try { saved = localStorage.getItem('lang'); } catch (e) {}
  var wanted = saved || ((navigator.language || '').toLowerCase().indexOf('ar') === 0 ? 'ar' : 'en');
  if (!ar && wanted === 'ar' && other[page] !== undefined) location.replace(other[page]);
  document.addEventListener('click', function (e) {
    var a = e.target.closest && e.target.closest('a[data-lang]');
    if (a) try { localStorage.setItem('lang', a.getAttribute('data-lang')); } catch (err) {}
  });
})();
