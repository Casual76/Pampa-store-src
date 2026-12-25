"""Un secondo lancio dopo un'interruzione, l'impronta attesa e la stampa del risultato."""

import base64
import copy
import hashlib
import json
import os
import subprocess
import sys
import unittest
from pathlib import Path

import test_release_flow as flow
from test_release_flow import APP, ASSETS, STORE

import publisher

NAME = "fluidify-2.0.apk"


class ResumeTests(flow.ReleaseFlowTests):
    """Un GitHub finto che ricorda: quello che si scrive resta, anche se il lancio cade subito dopo."""

    def setUp(self):
        super().setUp()
        self.app["stable"] = dict(version="1.0", releaseTag="stable-fluidify-v1.0", apkAsset="fluidify-1.0.apk", sha256="0" * 64)
        # Senza ramo scritto: così la prima pubblicazione ha qualcosa da scrivere anche nell'indice.
        self.index["apps"] = [dict(id="fluidify", repoOwner="Casual76", repoName="Fluidify", manifestPath="manifest.json", ref="")]
        self.files = {APP: {"app": self.app}, STORE: self.index}
        self.release = None
        self.broken = None
        self.sha = hashlib.sha256(self.phone.read_bytes()).hexdigest()

    def github(self, method, url, token, payload=None, **options):
        self.calls.append((method, url, payload))
        when, target = self.broken or (None, None)
        hit = target is not None and method == target[0] and url.startswith(target[1])
        if hit and when == "prima":
            raise publisher.GitHubHttpError(503, url, "")
        answer = self.answer(method, url, payload, half=hit and when == "a metà")
        if hit:
            raise publisher.GitHubHttpError(502, url, "")
        return answer

    def answer(self, method, url, payload, half):
        base = next((b for b in (APP, STORE) if url.startswith(b + "/contents/")), None)
        if base and method == "GET":
            text = json.dumps(self.files[base])
            return {"content": base64.b64encode(text.encode()).decode(), "sha": hashlib.sha1(text.encode()).hexdigest()}
        if base:
            self.assertEqual(hashlib.sha1(json.dumps(self.files[base]).encode()).hexdigest(), payload["sha"])
            self.files[base] = json.loads(base64.b64decode(payload["content"]))
            return {}
        if "/releases/tags/" in url:
            if self.release is None:
                raise publisher.GitHubHttpError(404, url, "")
            return copy.deepcopy(self.release)
        if url == APP + "/releases":
            self.assertIsNone(self.release, "una release sola")
            self.release = dict(id=5, tag_name=payload["tag_name"], target_commitish=payload["target_commitish"], upload_url=ASSETS + "{?name,label}", assets=[])
            return copy.deepcopy(self.release)
        if url.startswith(ASSETS):
            self.assertEqual([], self.release["assets"], "GitHub rifiuta un nome già occupato")
            self.release["assets"].append(dict(id=9, name=NAME, state="starter" if half else "uploaded", size=len(payload),
                                               digest=None if half else "sha256:" + hashlib.sha256(payload).hexdigest()))
            return {}
        if method == "DELETE" and url == APP + "/releases/assets/9":
            self.release["assets"].clear()
            return {}
        self.assertEqual(APP, url)
        return {"default_branch": "master"}

    def state(self):
        return copy.deepcopy((self.files, self.release))

    def test_riprende_da_ogni_punto_e_finisce_uguale(self):
        start = self.state()
        self.mcp()
        whole = self.state()
        self.assertEqual("2.0", whole[0][APP]["app"]["stable"]["version"])
        steps = [("POST", APP + "/releases"), ("POST", ASSETS), ("PUT", APP + "/contents/"), ("PUT", STORE + "/contents/")]
        for target in steps:
            for when in ("prima", "a metà", "dopo"):
                with self.subTest(passo=target, quando=when):
                    self.files, self.release = copy.deepcopy(start)
                    self.broken = (when, target)
                    with self.assertRaises(publisher.SkillError):
                        self.mcp()
                    self.broken = None
                    self.calls.clear()
                    result = self.mcp(expectedSha256=self.sha.upper())
                    self.assertEqual(whole, self.state())
                    self.assertEqual(target[1] != APP + "/releases" or when != "prima", "alreadyPublished" in result)
                    self.assertEqual(1, len(self.files[APP]["app"]["history"]), "la versione di prima una volta sola")
        self.calls.clear()
        self.assertIn("Non c'era niente da fare.", self.mcp()["notes"])
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})

    def test_un_app_ferma_si_pubblica_senza_toccare_l_indice(self):
        self.index["apps"][0]["ref"] = "c" * 40
        before = copy.deepcopy(self.index)
        self.mcp()
        self.assertEqual("2.0", self.files[APP]["app"]["stable"]["version"])
        self.assertEqual(before, self.files[STORE])
        self.assertEqual([], [url for method, url, _ in self.calls if method == "PUT" and url.startswith(STORE)])

    def test_non_riprende_una_release_diversa(self):
        self.mcp()
        good = self.state()
        for spoil in (dict(target_commitish="altro"), dict(assets=[dict(id=9, name=NAME, state="uploaded", size=1, digest="sha256:" + self.sha)]),
                      dict(assets=[dict(id=9, name=NAME, state="uploaded", size=self.phone.stat().st_size, digest=None)])):
            self.files, self.release = copy.deepcopy(good)
            self.release.update(spoil)
            self.calls.clear()
            with self.subTest(spoil=spoil), self.assertRaisesRegex(publisher.SkillError, "already exists"):
                self.mcp()
            self.assertEqual({"GET"}, {m for m, _, _ in self.calls})
        self.files, self.release = copy.deepcopy(good)
        self.release = None
        with self.assertRaisesRegex(publisher.SkillError, "release non c'è"):
            self.mcp()

    def test_stessa_versione_con_un_altro_apk_non_passa(self):
        self.mcp()
        self.phone.write_bytes(self.phone.read_bytes() + b" ")
        self.calls.clear()
        for force in (False, True):
            with self.assertRaisesRegex(publisher.SkillError, "altro APK"):
                self.mcp(force=force)
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})

    def test_note_scritte_col_blocco_note_di_windows(self):
        notes = self.root / "note.txt"
        notes.write_bytes("\ufeffCO₂ → meno\r\nseconda riga\r\n".encode("utf-8"))
        result = self.mcp(changelog="", changelogFile=str(notes), dryRun=True)
        self.assertEqual("CO₂ → meno\nseconda riga", result["appManifestPreview"]["app"]["stable"]["changelog"])

    def test_impronta_attesa(self):
        for wanted, message in (("0" * 64, "non è l'APK atteso"), ("abc", "64 cifre")):
            for dry in (False, True):
                with self.subTest(wanted=wanted, dry=dry), self.assertRaisesRegex(publisher.SkillError, message):
                    self.mcp(expectedSha256=wanted, dryRun=dry)
        self.assertEqual({"GET"}, {m for m, _, _ in self.calls})
        self.assertEqual("publish", self.cli("--expected-sha256", self.sha)["mode"])


# Le prove della classe madre girano già nel loro file: qui servono solo le sue fondamenta.
for inherited in [n for n in dir(flow.ReleaseFlowTests) if n.startswith("test")]:
    setattr(ResumeTests, inherited, None)


class PrintTests(unittest.TestCase):
    """La pubblicazione è finta, la stampa è quella vera in un processo suo."""

    CODE = ("import sys; sys.path.insert(0, sys.argv.pop(1)); import publisher; "
            "publisher.publish = lambda args: dict(notes='CO\\u2082 \\u2192 6 \\u00b5g'); {extra}; "
            "sys.argv = ['publisher.py', 'publish', '--channel', 'stable']; sys.exit(publisher.main())")

    def run_main(self, extra="pass", **options):
        return subprocess.run([sys.executable, "-c", self.CODE.format(extra=extra), str(Path(publisher.__file__).parent)],
                              env={**os.environ, "PYTHONIOENCODING": "cp1252", "PYTHONUTF8": "0"}, stderr=subprocess.PIPE,
                              **{"stdout": subprocess.PIPE, **options}, timeout=60)

    def test_console_di_windows(self):
        done = self.run_main()
        self.assertEqual((0, b""), (done.returncode, done.stderr))
        self.assertEqual("CO₂ → 6 µg", json.loads(done.stdout.decode("utf-8"))["notes"])

    def test_una_stampa_impossibile_non_cambia_l_esito(self):
        stuck = self.run_main(extra="publisher.use_utf8 = lambda *streams: None")
        self.assertEqual(0, stuck.returncode, stuck.stderr)
        self.assertIn(b"Operazione riuscita", stuck.stderr)
        if os.path.exists("/dev/full"):
            with open("/dev/full", "wb") as full:
                self.assertEqual(0, self.run_main(stdout=full).returncode)
        self.assertEqual(0, self.run_main(extra="sys.stdout.close()").returncode)


if __name__ == "__main__":
    unittest.main()
