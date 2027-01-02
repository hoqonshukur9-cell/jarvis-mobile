import asyncio
import hashlib
import json
import re
import urllib.parse
import urllib.request
from collections import OrderedDict
from flask import Flask, Response, jsonify, request
import edge_tts

app = Flask(__name__)

ALLOWED_VOICES = {
    "uz-UZ-SardorNeural",
    "uz-UZ-MadinaNeural",
}
DEFAULT_VOICE = "uz-UZ-SardorNeural"

AUDIO_CACHE = OrderedDict()
MAX_CACHE_ITEMS = 100

YT_CACHE = OrderedDict()
MAX_YT_CACHE_ITEMS = 150

YT_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)


async def _synthesize_bytes(text: str, voice: str, rate: str) -> bytes:
    communicate = edge_tts.Communicate(text=text, voice=voice, rate=rate)
    chunks = []
    async for chunk in communicate.stream():
        if chunk.get("type") == "audio":
            chunks.append(chunk["data"])
    return b"".join(chunks)


def synthesize_mp3(text: str, voice: str, rate: str = "+5%") -> bytes:
    key = hashlib.sha256(f"{voice}|{rate}|{text}".encode("utf-8")).hexdigest()
    cached = AUDIO_CACHE.get(key)
    if cached is not None:
        AUDIO_CACHE.move_to_end(key)
        return cached

    audio_bytes = asyncio.run(_synthesize_bytes(text, voice, rate))
    if len(audio_bytes) > 256:
        AUDIO_CACHE[key] = audio_bytes
        if len(AUDIO_CACHE) > MAX_CACHE_ITEMS:
            AUDIO_CACHE.popitem(last=False)
    return audio_bytes


def _fetch_yt_results_page(query: str) -> list:
    encoded = urllib.parse.quote_plus(query)
    url = f"https://www.youtube.com/results?search_query={encoded}&hl=uz"
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": YT_UA,
            "Accept-Language": "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7",
        },
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        html = resp.read().decode("utf-8", errors="ignore")

    results = []
    seen = set()

    m = re.search(r"var ytInitialData\s*=\s*(\{.*?\});\s*</script>", html, re.S)
    if not m:
        m = re.search(r'ytInitialData"\]\s*=\s*(\{.*?\});\s*</script>', html, re.S)
    if m:
        try:
            data = json.loads(m.group(1))
            stack = [data]
            while stack and len(results) < 8:
                node = stack.pop()
                if isinstance(node, dict):
                    vr = node.get("videoRenderer")
                    if isinstance(vr, dict):
                        vid = vr.get("videoId")
                        if vid and len(vid) == 11 and vid not in seen:
                            title_runs = (vr.get("title") or {}).get("runs") or []
                            title = "".join(r.get("text", "") for r in title_runs).strip()
                            if not title:
                                title = (vr.get("title") or {}).get("simpleText", "").strip()
                            owner_runs = (vr.get("ownerText") or {}).get("runs") or []
                            channel = "".join(r.get("text", "") for r in owner_runs).strip()
                            seen.add(vid)
                            results.append({
                                "videoId": vid,
                                "title": title,
                                "channel": channel,
                                "url": f"https://www.youtube.com/watch?v={vid}",
                            })
                        continue
                    for v in reversed(list(node.values())):
                        if isinstance(v, (dict, list)):
                            stack.append(v)
                elif isinstance(node, list):
                    for item in reversed(node):
                        if isinstance(item, (dict, list)):
                            stack.append(item)
        except Exception:
            pass

    if not results:
        for m2 in re.finditer(
            r'"videoId":"([a-zA-Z0-9_-]{11})".{0,500}?"title":\{"runs":\[\{"text":"([^"]+)"',
            html,
        ):
            vid, title = m2.group(1), m2.group(2)
            if vid not in seen:
                seen.add(vid)
                results.append({
                    "videoId": vid,
                    "title": title,
                    "channel": "",
                    "url": f"https://www.youtube.com/watch?v={vid}",
                })
                if len(results) >= 5:
                    break
    return results


def search_youtube_best(query: str, is_song: bool = True):
    norm_key = f"{int(is_song)}|{query.strip().lower()}"
    cached = YT_CACHE.get(norm_key)
    if cached is not None:
        YT_CACHE.move_to_end(norm_key)
        return cached

    attempts = [query]
    if is_song and len(query.split()) >= 3:
        attempts.append(f"{query} qo'shiq")
        attempts.append(f"{query} song lyrics")

    best = None
    for q in attempts:
        try:
            items = _fetch_yt_results_page(q)
            if items:
                best = items[0]
                break
        except Exception:
            continue

    if best is not None:
        YT_CACHE[norm_key] = best
        if len(YT_CACHE) > MAX_YT_CACHE_ITEMS:
            YT_CACHE.popitem(last=False)
    return best


@app.route("/", methods=["GET"])
@app.route("/health", methods=["GET"])
def health():
    return jsonify({
        "status": "ok",
        "service": "J.A.R.V.I.S. Uzbek Neural TTS & YouTube Search",
        "voices": sorted(ALLOWED_VOICES),
        "cached": len(AUDIO_CACHE),
        "yt_cached": len(YT_CACHE),
        "features": ["tts", "yt_search"],
    })


@app.route("/tts", methods=["GET", "POST"])
def tts():
    if request.method == "POST":
        data = request.get_json(silent=True) or {}
        text = str(data.get("text", "")).strip()
        voice = str(data.get("voice", DEFAULT_VOICE)).strip()
        rate = str(data.get("rate", "+5%")).strip() or "+5%"
    else:
        text = str(request.args.get("text", "")).strip()
        voice = str(request.args.get("voice", DEFAULT_VOICE)).strip()
        rate = str(request.args.get("rate", "+5%")).strip() or "+5%"

    if not text:
        return jsonify({"error": "text bo'sh"}), 400
    if len(text) > 1000:
        text = text[:1000]
    if voice not in ALLOWED_VOICES:
        voice = DEFAULT_VOICE

    try:
        mp3 = synthesize_mp3(text, voice, rate)
        if not mp3:
            return jsonify({"error": "audio bo'sh qaytdi"}), 502
        return Response(mp3, mimetype="audio/mpeg")
    except Exception as exc:
        return jsonify({"error": str(exc)}), 500


@app.route("/yt_search", methods=["GET", "POST"])
def yt_search():
    if request.method == "POST":
        data = request.get_json(silent=True) or {}
        query = str(data.get("q", "")).strip()
        is_song = bool(data.get("song", True))
    else:
        query = str(request.args.get("q", "")).strip()
        is_song = str(request.args.get("song", "1")).lower() not in ("0", "false", "no")

    if not query:
        return jsonify({"error": "q bo'sh"}), 400
    if len(query) > 250:
        query = query[:250]

    best = search_youtube_best(query, is_song=is_song)
    if not best:
        return jsonify({"error": "video topilmadi"}), 404
    return jsonify(best)


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=10000)
