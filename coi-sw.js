/* coi-sw.js: faz a pagina ficar "cross-origin isolated" no GitHub Pages (que nao deixa configurar cabecalhos).
   Isso libera o Stockfish multi-thread. Fica na mesma pasta do index.html. Nao guarda nada em cache. */
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (e) { e.waitUntil(self.clients.claim()); });
self.addEventListener('fetch', function (e) {
  var r = e.request;
  if (r.cache === 'only-if-cached' && r.mode !== 'same-origin') return;
  var u = new URL(r.url);
  if (u.origin !== self.location.origin) return;           // outros sites: o navegador resolve sozinho
  e.respondWith(
    fetch(r).then(function (res) {
      if (res.status === 0) return res;                    // redirecionamento opaco
      var h = new Headers(res.headers);
      h.set('Cross-Origin-Embedder-Policy', 'require-corp');
      h.set('Cross-Origin-Opener-Policy', 'same-origin');
      h.set('Cross-Origin-Resource-Policy', 'same-origin');
      return new Response(res.body, {status: res.status, statusText: res.statusText, headers: h});
    }).catch(function () { return Response.error(); })
  );
});
