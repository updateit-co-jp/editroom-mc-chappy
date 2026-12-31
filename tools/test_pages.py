"""Regression checks for the published HTML, run with python3 tools/test_pages.py."""
from collections import Counter
from html.parser import HTMLParser
import re
import unittest
from urllib.parse import unquote, urljoin, urlsplit

from localize import MARKERS, ROOT, SITE, JP, pages


class Document(HTMLParser):
    def __init__(self, file):
        super().__init__()
        self.text = []
        self.lang = None
        self.links = []
        self.link_texts = []
        self.current_link = None
        self.resources = []
        self.ids = []
        self.codes = []
        self.in_code = False
        self.feed(file.read_text(encoding="utf-8"))

    def handle_starttag(self, name, attrs):
        a = dict(attrs)
        if name == "html":
            self.lang = a["lang"]
        if "id" in a:
            self.ids.append(a["id"])
        if name == "code":
            self.in_code = True
            self.codes.append("")
        if "href" in a:
            self.links.append((name, a))
            if name == "a":
                self.current_link = [a["href"], ""]
        for key in ("href", "src"):
            if key in a:
                self.resources.append(a[key])
        if a.get("property") in {"og:image", "og:url"}:
            self.resources.append(a["content"])

    def handle_data(self, data):
        self.text.append(data)
        if self.current_link is not None:
            self.current_link[1] += data
        if self.in_code:
            self.codes[-1] += data

    def handle_endtag(self, name):
        if name == "a" and self.current_link is not None:
            self.link_texts.append(self.current_link)
            self.current_link = None
        if name == "code":
            self.in_code = False


class PublishedPages(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.jp = [p.relative_to(ROOT) for p in pages()]
        cls.docs = {p: Document(ROOT / p) for src in cls.jp for p in [src, "en" / src]}

    def url(self, p):
        return urljoin(SITE, p.as_posix().removesuffix("index.html"))

    def test_languages_and_switches(self):
        for page, doc in self.docs.items():
            with self.subTest(page=str(page)):
                en = page.parts[0] == "en"
                ja_page = page.relative_to("en") if en else page
                en_page = "en" / ja_page
                self.assertEqual(doc.lang, "en" if en else "ja")
                self.assertEqual({a["hreflang"]: urljoin(self.url(page), a["href"]) for t, a in doc.links
                                  if t == "link" and a.get("rel") == "alternate"},
                                 {"ja": self.url(ja_page), "en": self.url(en_page)})
                self.assertEqual([(a["hreflang"], a["lang"], urljoin(self.url(page), a["href"])) for t, a in doc.links
                                  if t == "a" and a.get("rel") == "alternate"],
                                 [("ja", "ja", self.url(ja_page))] if en else [("en", "en", self.url(en_page))])

    def test_local_links_assets_and_fragments(self):
        for page, doc in self.docs.items():
            for ref in doc.resources:
                with self.subTest(page=str(page), link=ref):
                    url = urljoin(self.url(page), ref)
                    if not url.startswith(SITE):
                        self.assertTrue(urlsplit(ref).scheme, "relative link escaped the project prefix")
                        continue
                    parts = urlsplit(url.removeprefix(SITE))
                    path = ROOT / unquote(parts.path)
                    if path.is_dir():
                        path /= "index.html"
                    self.assertTrue(path.is_file(), url)
                    if parts.fragment:
                        self.assertIn(unquote(parts.fragment), self.docs[path.relative_to(ROOT)].ids)

    def test_translation_parity(self):
        for src in self.jp:
            with self.subTest(page=str(src)):
                dst = "en" / src
                ja, en = self.docs[src], self.docs[dst]
                self.assertFalse(JP.search(MARKERS.sub("", (ROOT / dst).read_text(encoding="utf-8"))),
                                 "Japanese text outside language navigation")
                self.assertEqual(ja.ids, en.ids)
                self.assertEqual(len(set(en.ids)), len(en.ids))
                self.assertEqual(ja.codes, en.codes, "Eclipse URLs and example commands must not be translated")
                external = lambda doc: Counter(a["href"] for t, a in doc.links if t == "a"
                                               and urlsplit(a["href"]).scheme)
                outgoing = external(ja)
                if SITE in outgoing:
                    outgoing[SITE + "en/"] += outgoing.pop(SITE)
                self.assertEqual(outgoing, external(en))
                versions = re.compile(r"v?\d+(?:\.\d+)+(?:-dev\d+)?|20\d\d-\d\d|Java 21")
                self.assertEqual(Counter(versions.findall(" ".join(ja.text))),
                                 Counter(versions.findall(" ".join(en.text))))

    def test_japanese_resource_labels(self):
        # Direct release pages currently have Japanese release notes.
        # The two detailed guides also have Japanese text only.
        # Revisit these expectations when those resources are translated.
        github = "https://github.com/updateit-co-jp/editroom-mc-chappy/"
        guides = {"blob/main/docs/install.md", "blob/main/docs/codex-cli-setup.md"}
        for page, doc in self.docs.items():
            if page.parts[0] != "en":
                continue
            for href, label in doc.link_texts:
                if not href.startswith(github):
                    continue
                destination = href.removeprefix(github)
                with self.subTest(page=str(page), link=href):
                    if destination in guides or destination.startswith("releases/tag/"):
                        self.assertIn("in Japanese", label,
                                      "Language notice must be part of the link text")

    def test_p2_urls_still_address_repositories(self):
        # English HTML paths explain the p2 sites; they must never be installed in Eclipse.
        for page, doc in self.docs.items():
            for code in doc.codes:
                if code.startswith(SITE):
                    self.assertTrue(code.startswith(SITE + "updates/"))
                    self.assertTrue((ROOT / code.removeprefix(SITE) / "p2.index").is_file())
                    if (page.parts[1:] if page.parts[0] == "en" else page.parts)[0] in {"install", "prerelease"}:
                        self.assertIn(code, [urljoin(self.url(page), a["href"]) for t, a in doc.links if t == "a"])
        self.assertFalse(list((ROOT / "en").rglob("p2.index")))


if __name__ == "__main__":
    unittest.main()
