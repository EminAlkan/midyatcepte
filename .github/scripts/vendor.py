"""Derleme sırasında web kütüphanelerini ve yazı tiplerini uygulamanın içine indirir (hızlı ve internetsiz açılış)."""
import os, re, urllib.request

V = "app/src/main/assets/vendor"
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"

def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    for i in range(4):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return r.read()
        except Exception as e:
            last = e
    raise last

def save(rel, data):
    path = os.path.join(V, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "wb").write(data)
    print(f"{rel}  {len(data)} bayt")

FB = "https://www.gstatic.com/firebasejs/9.23.0/"
for f in ["firebase-app-compat.js", "firebase-auth-compat.js", "firebase-database-compat.js"]:
    save("firebase/" + f, fetch(FB + f))
save("qrious/qrious.min.js", fetch("https://cdnjs.cloudflare.com/ajax/libs/qrious/4.0.2/qrious.min.js"))

def font(name, url):
    css = fetch(url).decode("utf-8")
    n = 0
    def repl(m):
        nonlocal n
        n += 1
        fname = f"{name}-{n}.woff2"
        save("fonts/" + fname, fetch(m.group(1)))
        return f"url({fname})"
    css = re.sub(r"url\((https://[^)]+)\)", repl, css)
    save(f"fonts/{name}.css", css.encode("utf-8"))

font("inter", "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700;800&display=swap")
font("material-icons-round", "https://fonts.googleapis.com/icon?family=Material+Icons+Round&display=block")
