/*
 * Midyat Cepte - Android köprüsü
 *  - Dosya indirme (CSV, takvim .ics)      -> İndirilenler/MidyatCepte
 *  - navigator.share                       -> Android paylaşım menüsü
 *  - window.open / dış bağlantılar         -> ilgili uygulama (WhatsApp, Haritalar, tarayıcı)
 *  - Notification API                      -> gerçek Android bildirimleri
 *  - Oturum bilgisi                        -> uygulama kapalıyken mesaj/ilan bildirimleri için
 *  - Tema rengi                            -> durum çubuğu ve alt çubuk renkleri
 */
(function () {
    if (!window.Android) return;

    var STORE_URL = 'https://play.google.com/store/apps/details?id=com.midyatcepte.app';
    // Web sitenizin adresi (ör. https://www.midyatcepte.com/). Boşsa paylaşımlarda Play Store bağlantısı gider.
    var WEB_BASE = '';

    window.AndroidApp = {
        storeUrl: STORE_URL,
        shareBase: function (route) {
            if (WEB_BASE) return WEB_BASE.replace(/\/?$/, '/') + (route ? '#/' + route : '');
            return STORE_URL;
        }
    };

    try { Object.defineProperty(navigator, 'standalone', { get: function () { return true; }, configurable: true }); } catch (e) {}

    function blobToBase64(blob) {
        return new Promise(function (resolve, reject) {
            var r = new FileReader();
            r.onload = function () { var s = String(r.result); resolve(s.substring(s.indexOf(',') + 1)); };
            r.onerror = function () { reject(r.error); };
            r.readAsDataURL(blob);
        });
    }

    /* ---------- İndirme ---------- */
    var originalClick = HTMLAnchorElement.prototype.click;
    HTMLAnchorElement.prototype.click = function () {
        var href = this.href || '';
        if (this.hasAttribute('download') && (href.indexOf('blob:') === 0 || href.indexOf('data:') === 0)) {
            var name = this.getAttribute('download') || 'dosya';
            fetch(href).then(function (r) { return r.blob(); }).then(function (b) {
                return blobToBase64(b).then(function (d) { Android.saveFile(name, b.type || '', d); });
            }).catch(function () { Android.toast('Dosya kaydedilemedi'); });
            return;
        }
        return originalClick.apply(this, arguments);
    };
    document.addEventListener('click', function (e) {
        var a = e.target && e.target.closest ? e.target.closest('a[download]') : null;
        if (a && /^(blob|data):/.test(a.href)) { e.preventDefault(); a.click(); }
    }, true);

    /* ---------- Paylaşım ---------- */
    function share(data) {
        data = data || {};
        var files = Array.prototype.slice.call(data.files || []);
        return Promise.all(files.map(function (f) {
            return blobToBase64(f).then(function (b64) { return { name: f.name || 'dosya', mime: f.type || '', b64: b64 }; });
        })).then(function (list) {
            Android.share(JSON.stringify({ title: data.title || '', text: data.text || '', url: data.url || '', files: list }));
        });
    }
    try {
        Object.defineProperty(navigator, 'share', { value: share, configurable: true });
        Object.defineProperty(navigator, 'canShare', { value: function () { return true; }, configurable: true });
    } catch (e) { navigator.share = share; navigator.canShare = function () { return true; }; }

    window.open = function (url) { if (url) Android.openExternal(String(url)); return null; };

    /* ---------- Bildirimler ---------- */
    var permCallbacks = [];
    function AndroidNotification(title, opts) {
        opts = opts || {};
        var route = (opts.data && opts.data.route) || '';
        try { Android.notify(String(title || ''), String(opts.body || ''), String(opts.tag || ''), String(route)); } catch (e) {}
    }
    AndroidNotification.requestPermission = function (cb) {
        return new Promise(function (resolve) {
            permCallbacks.push(function (p) { resolve(p); if (typeof cb === 'function') cb(p); });
            Android.requestNotificationPermission();
        });
    };
    Object.defineProperty(AndroidNotification, 'permission', { get: function () { return Android.notificationPermission(); } });
    window.__androidNotifResult = function (p) {
        var l = permCallbacks; permCallbacks = [];
        l.forEach(function (f) { try { f(p); } catch (e) {} });
        try { if (window.Router && Router.refresh) Router.refresh('*'); } catch (e) {}
    };
    window.Notification = AndroidNotification;

    /* ---------- Oturum: uygulama kapalıyken mesaj bildirimleri için ---------- */
    var lastAuth = null;
    setInterval(function () {
        try {
            var u = window.firebase && firebase.apps && firebase.apps.length ? firebase.auth().currentUser : null;
            var state = {
                uid: u ? u.uid : '',
                role: (window.S && S.role) || 'guest',
                refreshToken: u ? (u.refreshToken || '') : ''
            };
            var s = JSON.stringify(state);
            if (s !== lastAuth) { lastAuth = s; Android.setSession(s); }
        } catch (e) {}
    }, 3000);

    /* ---------- Tema rengi: telefonun üst/alt çubukları uygulamayla aynı renkte ---------- */
    var lastColors = '';
    function syncColors() {
        try {
            var top = document.getElementById('topbar');
            var nav = document.querySelector('.bnav');
            var c1 = top ? getComputedStyle(top).backgroundColor : '';
            var c2 = nav ? getComputedStyle(nav).backgroundColor : '';
            var bg = getComputedStyle(document.body).backgroundColor;
            if (!c1 || c1 === 'rgba(0, 0, 0, 0)' || c1 === 'transparent') c1 = bg;
            if (!c2 || c2 === 'rgba(0, 0, 0, 0)' || c2 === 'transparent') c2 = bg;
            var s = c1 + '|' + c2;
            if (s !== lastColors) { lastColors = s; Android.setBarColors(c1, c2); }
        } catch (e) {}
    }
    document.addEventListener('DOMContentLoaded', function () {
        syncColors();
        new MutationObserver(function () { setTimeout(syncColors, 50); })
            .observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'style', 'class'] });
        setInterval(syncColors, 2000);
    });
})();
