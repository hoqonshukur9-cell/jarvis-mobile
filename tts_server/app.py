import asyncio
import hashlib
from collections import OrderedDict
from flask import Flask, Response, jsonify, request
import edge_tts

app = Flask(__name__)

ALLOWED_VOICES = {
    "uz-UZ-SardorNeural",
    "uz-UZ-MadinaNeural",
}
DEFAULT_VOICE = "uz-UZ-SardorNeural"

# Tezkor xotira keshi (takroriy javoblar 10ms da qaytadi)
AUDIO_CACHE = OrderedDict()
MAX_CACHE_ITEMS = 100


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


@app.route("/", methods=["GET"])
@app.route("/health", methods=["GET"])
def health():
    return jsonify({
        "status": "ok",
        "service": "J.A.R.V.I.S. Uzbek Neural TTS",
        "voices": sorted(ALLOWED_VOICES),
        "cached": len(AUDIO_CACHE),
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


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=10000)
