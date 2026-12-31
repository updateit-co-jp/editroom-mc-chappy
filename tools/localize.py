"""Build static English pages from the Japanese HTML and the English message catalog."""
import argparse
from collections import Counter
from html import escape
from html.parser import HTMLParser
import json
from pathlib import Path
import posixpath
import re
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
SITE = "https://updateit-co-jp.github.io/editroom-mc-chappy/"
JP = re.compile(r"[\u3000-\u303f\u3040-\u30ff\u3400-\u9fff\uff01-\uff60]")
SLOTS = re.compile(r"\{(\d+)\}")
BLOCKS = {"a", "dd", "dt", "h1", "h2", "h3", "li", "p", "td", "th", "title"}
MARKERS = re.compile(r" *<!-- locale:start -->.*?<!-- locale:end -->\n", re.S)


def directory(path):
    return path.parent.as_posix().removeprefix(".").strip("/")


def path_to(target, source):
    return posixpath.relpath(target or ".", source or ".") + "/"


def add_navigation(source, route, lang):
    """Place ordinary links in the static HTML; never redirect by browser language."""
    other = "ja" if lang == "en" else "en"
    titles = {"ja": "日本語", "en": "English"}
    dirs = {"ja": route, "en": posixpath.join("en", route)}
    links = "".join(f'  <link rel="alternate" hreflang="{key}" href="{SITE}{p.strip("/") + "/" if p.strip("/") else ""}">\n'
                    for key, p in dirs.items())
    switch = (f'        <a lang="{other}" hreflang="{other}" rel="alternate" '
              f'href="{path_to(dirs[other], dirs[lang])}">{titles[other]}</a>\n')
    if "</head>" not in source or source.count("      </nav>\n    </div>\n  </header>") != 1:
        raise ValueError(f"Missing site head/header in {route or '/'}")
    return (source.replace("</head>", "  <!-- locale:start -->\n" + links + "  <!-- locale:end -->\n</head>", 1)
            .replace("      </nav>\n    </div>\n  </header>",
                     "        <!-- locale:start -->\n" + switch + "        <!-- locale:end -->\n"
                     "      </nav>\n    </div>\n  </header>", 1))


class English(HTMLParser):
    """Translate whole messages so inline links/emphasis can move with the prose.

    Each {n} stands for an original inline HTML tag. Links, attributes and
    markup stay in the source; the catalog contains only text and placeholders.
    """
    def __init__(self, path, catalog):
        super().__init__(convert_charrefs=False)
        self.path = path
        self.catalog = catalog
        self.output = []
        self.group = None
        self.pieces = []
        self.tags = []

    def translate(self, value):
        if not JP.search(value):
            return value
        if value not in self.catalog:
            raise ValueError(f"{self.path}: missing English translation: {value}")
        return self.catalog[value]

    def literal(self, s):
        if self.group is None:
            self.output.append(s)
        else:
            self.pieces.append(s)

    def token(self, s):
        if self.group is None:
            self.output.append(s)
        else:
            self.pieces.append("{" + str(len(self.tags)) + "}")
            self.tags.append(s)

    def handle_decl(self, decl):
        self.token("<!" + decl + ">")

    def handle_comment(self, data):
        self.token("<!--" + data + "-->")

    def handle_starttag(self, name, attrs):
        attrs = dict(attrs)
        raw = self.get_starttag_text()
        for key, original in attrs.items():
            if original is None:
                continue
            value = original
            if name == "html" and key == "lang":
                value = "en"
            if key in {"alt", "aria-label", "title"} or (
                key == "content" and (attrs.get("name") == "description" or attrs.get("property") == "og:title")
            ):
                value = self.translate(value)
            if key == "content" and attrs.get("property") == "og:image" and value == SITE + "banner.png":
                value = SITE + "en/banner.png"
            if key == "content" and attrs.get("property") == "og:url":
                value = SITE + "en/" + value.removeprefix(SITE)
            if name == "a" and key == "href" and value == SITE:
                value += "en/"  # This product's home link in the shared EDITROOM footer.
            if key in {"href", "src"} and not urlsplit(value).scheme and not value.startswith(("/", "#")):
                # HTML routes keep their relative layout below /en/. Non-HTML
                # assets and the href advertised as a p2 URL must stay canonical.
                resource = name == "img" or (name == "link" and attrs.get("rel") in {"icon", "stylesheet"})
                p2 = self.path.parts[0] in {"install", "prerelease"} and "updates/" in value
                if resource or p2:
                    target = posixpath.normpath(posixpath.join(directory(self.path), value))
                    value = posixpath.relpath(target, posixpath.join("en", directory(self.path)))
                    if original.endswith("/"):
                        value += "/"
            if original != value:
                raw = re.sub(r'(?<=\s)' + re.escape(key) + r'="[^"]*"',
                             lambda _: key + '="' + escape(value, quote=True) + '"', raw, count=1)
        self.token(raw)
        if self.group is None and name in BLOCKS:
            self.group = name
            self.pieces = []
            self.tags = []

    def handle_startendtag(self, name, attrs):
        self.handle_starttag(name, attrs)

    def handle_endtag(self, name):
        if self.group == name:
            message = "".join(self.pieces)
            translated = self.translate(message)
            if Counter(SLOTS.findall(translated)) != Counter(str(i) for i in range(len(self.tags))):
                raise ValueError(f"{self.path}: lost or repeated inline markup: {message}")
            if translated != message:
                translated = escape(translated, quote=False)
            self.output.append(SLOTS.sub(lambda m: self.tags[int(m[1])], translated))
            self.group = None
        self.token("</" + name + ">")

    def handle_data(self, data):
        self.literal(data if self.group is not None else self.translate(data))

    def handle_entityref(self, ref):
        self.token("&" + ref + ";")

    def handle_charref(self, ref):
        self.token("&#" + ref + ";")


def pages():
    return sorted(p for p in ROOT.rglob("*.html")
                  if p.relative_to(ROOT).parts[0] not in {"en", ".git"})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="report stale pages without writing")
    args = parser.parse_args()
    catalog = json.loads((ROOT / "tools/en.json").read_text(encoding="utf-8"))
    changes = []
    expected = set()
    for file in pages():
        path = file.relative_to(ROOT)
        original = MARKERS.sub("", file.read_text(encoding="utf-8"))
        route = directory(path)
        english = English(path, catalog)
        english.feed(original)
        english.close()
        if english.group is not None:
            raise ValueError(f"{path}: unclosed {english.group}")
        dst = ROOT / "en" / path
        expected.add(dst)
        for out, text in [(file, add_navigation(original, route, "ja")),
                          (dst, add_navigation("".join(english.output), route, "en"))]:
            if not out.exists() or out.read_text(encoding="utf-8") != text:
                changes.append(str(out.relative_to(ROOT)))
                if not args.check:
                    out.parent.mkdir(parents=True, exist_ok=True)
                    out.write_text(text, encoding="utf-8")
    extra = set((ROOT / "en").rglob("*.html")) - expected
    if extra:
        raise SystemExit("Remove obsolete English pages manually: " + ", ".join(str(p.relative_to(ROOT)) for p in sorted(extra)))
    if args.check and changes:
        raise SystemExit("Regenerate these pages: " + ", ".join(changes))
    print(f"{len(expected)} page pairs; {len(changes)} files " + ("out of date" if args.check else "updated"))


if __name__ == "__main__":
    main()
