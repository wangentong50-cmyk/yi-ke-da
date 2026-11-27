"""A bounded stdin/stdout worker owned by the storefront JVM. No network/audio files/logged transcripts."""
import argparse, base64, io, json, re, subprocess, sys, time, wave
from pathlib import Path
import numpy as np
import sherpa_onnx
from offline_speech_text import finalize, merge_regions

MAX_SECONDS = 122  # 120s UI limit + 2s browser scheduling/final-frame tolerance.
MAX_BYTES = 4*1024*1024

def decode_audio(data, ffmpeg):
    if not data or len(data) > MAX_BYTES: raise ValueError('AUDIO_SIZE')
    result = subprocess.run([ffmpeg, '-hide_banner', '-loglevel', 'error', '-protocol_whitelist', 'pipe',
                             '-i', 'pipe:0', '-t', '122.1', '-ac', '1', '-ar', '16000', '-f', 'f32le', 'pipe:1'],
                            input=data, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=15)
    if result.returncode: raise ValueError('INVALID_AUDIO')
    samples = np.frombuffer(result.stdout, dtype=np.float32).copy()
    if len(samples) < 1600 or len(samples) > MAX_SECONDS*16000: raise ValueError('AUDIO_DURATION')
    if not np.isfinite(samples).all(): raise ValueError('INVALID_AUDIO')
    return samples

PUNCTUATION_MODEL='sherpa-onnx-punct-ct-transformer-zh-en-vocab272727-2024-04-12-int8'

class Engine:
    def __init__(self, directory, punctuation_model=None):
        model = Path(directory)
        self.recognizer = sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=str(model/'model.int8.onnx'), tokens=str(model/'tokens.txt'),
            num_threads=4, use_itn=True, language='zh', provider='cpu', debug=False)
        config = sherpa_onnx.VadModelConfig()
        config.silero_vad.model = str(model.parent/'silero_vad.onnx')
        config.silero_vad.min_silence_duration = 0.65
        config.silero_vad.min_speech_duration = 0.15
        config.silero_vad.max_speech_duration = 20
        config.sample_rate = 16000
        config.num_threads = 1
        self.vad_config = config
        punctuation=Path(punctuation_model) if punctuation_model else model.parent/PUNCTUATION_MODEL/'model.int8.onnx'
        self.punctuator=None
        if punctuation.is_file():
            try:
                self.punctuator=sherpa_onnx.OfflinePunctuation(sherpa_onnx.OfflinePunctuationConfig(
                    model=sherpa_onnx.OfflinePunctuationModelConfig(ct_transformer=str(punctuation),num_threads=2,debug=False,provider='cpu')))
            except Exception:pass
        self.last_diagnostics={}

    def transcribe(self, samples):
        vad = sherpa_onnx.VoiceActivityDetector(self.vad_config, buffer_size_in_seconds=125)
        window = self.vad_config.silero_vad.window_size
        regions = []
        for start in range(0, len(samples), window):
            chunk = samples[start:start+window]
            if len(chunk) < window: chunk = np.pad(chunk, (0, window-len(chunk)))
            vad.accept_waveform(chunk)
            while not vad.empty():
                regions.append((vad.front.start, vad.front.start+len(vad.front.samples))); vad.pop()
        vad.flush()
        while not vad.empty():
            regions.append((vad.front.start, vad.front.start+len(vad.front.samples))); vad.pop()
        detected=len(regions)
        regions=merge_regions(regions)
        text = []
        for index,(start,end) in enumerate(regions):
            # Preserve quiet initial consonants before VAD fires, without crossing neighboring speech.
            start=max(regions[index-1][1] if index else 0, start-4000)
            end=min(regions[index+1][0] if index+1<len(regions) else len(samples),end+3200)
            part=samples[start:end]
            stream = self.recognizer.create_stream()
            stream.accept_waveform(16000, part)
            self.recognizer.decode_stream(stream)
            result = re.sub(r'<\|[^>]*\|>', '', stream.result.text).strip()
            if result: text.append(result)
        result,mode=finalize(text,self.punctuator)
        self.last_diagnostics={'detectedRegions':detected,'decodedRegions':len(regions),'punctuation':mode}
        return result

def main():
    sys.stdout.reconfigure(encoding='utf-8')
    parser = argparse.ArgumentParser(); parser.add_argument('--model-directory', required=True); parser.add_argument('--ffmpeg', required=True)
    args = parser.parse_args(); engine = Engine(args.model_directory)
    print(json.dumps({'ready': True, 'engine': 'sensevoice-int8', 'offline': True,'punctuationReady':engine.punctuator is not None}), flush=True)
    for line in sys.stdin.buffer:
        if len(line) > 12*1024*1024: break
        started = time.monotonic(); ident = ''
        try:
            request = json.loads(line); ident = request.get('id', '')
            audio = base64.b64decode(request['audio'], validate=True)
            samples = decode_audio(audio, args.ffmpeg)
            text = engine.transcribe(samples)
            response = {'id': ident, 'text': text, 'audioSeconds': round(len(samples)/16000, 3),
                        'elapsedMs': round((time.monotonic()-started)*1000), 'engine': 'sensevoice-int8', 'offline': True,
                        'diagnostics':engine.last_diagnostics}
        except Exception as error:
            response = {'id': ident, 'error': str(error) if isinstance(error, ValueError) else 'RECOGNITION_FAILED'}
        print(json.dumps(response, ensure_ascii=True), flush=True)

if __name__ == '__main__': main()
