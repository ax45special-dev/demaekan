#!/usr/bin/env python3
"""
読み上げ用の声の部品を AivisSpeech Engine で作り、app/src/main/assets/voice/ に書き出す。

使い方: AivisSpeech Engine を起動し（http://localhost:10101）、声「花音」を入れてから
    python3 tools/gen_voice.py
を実行する。ffmpeg（libvorbis）が必要。

読み方の決まり（利用者が聞き比べて選んだもの）
- 金額・距離のまとまりは1つのアクセント句にし、最初の音を高くする（「セ高」「ヨ高」）
- 末尾に「です」を付ける
範囲は Voice.kt の Clips と合わせる。
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request

ENGINE = "http://localhost:10101"
VOICE_NAME = "花音"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "voice")
VOICE_KT = os.path.join(ROOT, "app", "src", "main", "java", "com", "example", "offerjudge", "Voice.kt")

YEN_MIN, YEN_MAX, KM_MAX = 100, 5000, 30


def post(path, body=None):
    req = urllib.request.Request(ENGINE + path, data=body, method="POST",
                                 headers={"Content-Type": "application/json"})
    return urllib.request.urlopen(req).read()


def speaker_id():
    for s in json.load(urllib.request.urlopen(ENGINE + "/speakers")):
        if s["name"] == VOICE_NAME:
            return s["styles"][0]["id"]
    sys.exit(f"声「{VOICE_NAME}」がエンジンに入っていません")


def fix_numbers(q):
    """「〜円です」「〜キロです」のまとまりを1つのアクセント句にして、最初の音を高くする"""
    out, grp = [], []
    phrases = q["accent_phrases"]
    for a in phrases:
        grp.append(a)
        if a["pause_mora"] is not None or a["moras"][-1]["text"] in ".,!?" or a is phrases[-1]:
            txt = "".join(m["text"] for g in grp for m in g["moras"]).rstrip(".,!?")
            if txt.endswith("エンデス") or txt.endswith("キロデス"):
                head = grp[0]
                for g in grp[1:]:
                    head["moras"] += g["moras"]
                head["pause_mora"] = grp[-1]["pause_mora"]
                head["accent"] = 1
                out.append(head)
            else:
                out += grp
            grp = []
    q["accent_phrases"] = out
    return q


def synth(sid, text, path):
    q = json.loads(post(f"/audio_query?speaker={sid}&text={urllib.parse.quote(text)}"))
    q = fix_numbers(q)
    q["prePhonemeLength"] = 0.05
    q["postPhonemeLength"] = 0.08
    wav = post(f"/synthesis?speaker={sid}", json.dumps(q).encode())
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with tempfile.NamedTemporaryFile(suffix=".wav") as f:
        f.write(wav)
        f.flush()
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", f.name,
                        "-ac", "1", "-ar", "24000", "-c:a", "libvorbis", "-q:a", "3", path], check=True)


def heads():
    """Voice.kt の Tone から (TONE, VERDICT, セリフ) を取り出す"""
    src = open(VOICE_KT, encoding="utf-8").read()
    for m in re.finditer(r'(\w+)\("[^"]*", mapOf\((.*?)\)\)', src, re.S):
        for v, line in re.findall(r'Verdict\.(\w+) to "([^"]+)"', m.group(2)):
            yield m.group(1), v, line


def km_text(tenths):
    return str(tenths // 10) if tenths % 10 == 0 else f"{tenths // 10}.{tenths % 10}"


def main():
    sid = speaker_id()
    jobs = [(f"head/{t}_{v}.ogg", line) for t, v, line in heads()]
    for n in range(YEN_MIN, YEN_MAX + 1, 100):
        jobs.append((f"rate/{n}.ogg", f"時給、{n}円です。"))
        jobs.append((f"yen/{n}.ogg", f"{n}円です。"))
    for d in list(range(1, 100)) + list(range(100, KM_MAX * 10 + 1, 10)):
        jobs.append((f"km/{d}.ogg", f"{km_text(d)}キロです。"))
    for i, (name, text) in enumerate(jobs, 1):
        synth(sid, text, os.path.join(OUT, name))
        print(f"{i}/{len(jobs)} {name} {text}", flush=True)


if __name__ == "__main__":
    main()
