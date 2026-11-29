"""WebRTC audio transport for FreeTime voice calls.

The Android clients use WebRTC (DTLS-SRTP with Opus).  This module gives the
desktop client the same media path: aiortc builds the peer connection while
sounddevice captures the microphone and plays the remote track.  Offer, answer
and ICE still travel through the existing REST + Socket.IO call endpoints, so
the server needs no media changes.

The import is deliberately optional.  Chat, groups and file transfer keep
working on a machine without aiortc/sounddevice; only starting a call reports
that the extra packages are missing.
"""

from __future__ import annotations

import asyncio
import fractions
import json
import logging
import threading
from typing import Any, Callable, Dict, List, Optional

log = logging.getLogger("call_media")

SAMPLE_RATE = 48_000
FRAME_SAMPLES = 960  # 20 ms at 48 kHz
ICE_SERVERS = (
    "stun:stun.l.google.com:19302",
    "stun:stun1.l.google.com:19302",
    "stun:stun2.l.google.com:19302",
    {"urls": "turn:openrelay.metered.ca:80", "username": "openrelayproject", "credential": "openrelayproject"},
    {"urls": "turn:openrelay.metered.ca:443", "username": "openrelayproject", "credential": "openrelayproject"},
    {"urls": "turn:openrelay.metered.ca:443?transport=tcp", "username": "openrelayproject", "credential": "openrelayproject"},
)

try:  # optional dependency set
    import numpy as np
    import av
    from aiortc import (
        RTCConfiguration,
        RTCIceCandidate,
        RTCIceServer,
        RTCPeerConnection,
        RTCSessionDescription,
    )
    from aiortc.mediastreams import MediaStreamError, MediaStreamTrack
except Exception as exc:  # pragma: no cover - depends on host packages
    np = None  # type: ignore[assignment]
    av = None  # type: ignore[assignment]
    RTCConfiguration = None  # type: ignore[assignment]
    RTCIceCandidate = None  # type: ignore[assignment]
    RTCIceServer = None  # type: ignore[assignment]
    RTCPeerConnection = None  # type: ignore[assignment]
    RTCSessionDescription = None  # type: ignore[assignment]
    MediaStreamError = Exception  # type: ignore[assignment,misc]
    MediaStreamTrack = object  # type: ignore[assignment,misc]
    _AIORTC_ERROR = str(exc)
else:
    _AIORTC_ERROR = ""

try:
    import sounddevice as sd
except Exception as exc:  # pragma: no cover - depends on host packages
    sd = None  # type: ignore[assignment]
    _SOUND_ERROR = str(exc)
else:
    _SOUND_ERROR = ""


def available() -> bool:
    """True when the WebRTC media stack can be used on this machine."""
    return bool(RTCPeerConnection is not None and np is not None and av is not None)


def unavailable_reason() -> str:
    if available():
        return ""
    if _AIORTC_ERROR:
        return f"aiortc is not available ({_AIORTC_ERROR})"
    return "aiortc is not installed"


def _extract_sdp(value: Any) -> str:
    """Accept a raw SDP, ``{"sdp": ...}`` dict, or a JSON string of either."""
    if isinstance(value, dict):
        value = value.get("sdp") or value.get("description") or ""
    if isinstance(value, str) and value.strip().startswith("{"):
        try:
            parsed = json.loads(value)
        except Exception:
            parsed = None
        if isinstance(parsed, dict):
            value = parsed.get("sdp") or parsed.get("description") or value
    return value if isinstance(value, str) else ""


def _candidate_dict(value: Any) -> Optional[Dict[str, Any]]:
    """Normalise an ICE candidate from a dict or JSON string."""
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except Exception:
            return None
    if not isinstance(value, dict):
        return None
    sdp = value.get("sdp") or value.get("candidate") or ""
    if not sdp:
        return None
    return {
        "sdp": sdp,
        "sdpMid": value.get("sdpMid") or value.get("sdp_mid"),
        "sdpMLineIndex": value.get("sdpMLineIndex", value.get("sdp_mline_index", 0)),
    }


def _rtc_candidate(data: Dict[str, Any]):
    """Build an aiortc ICE candidate from a trickled candidate payload.

    aiortc 1.16 replaced the ``RTCIceCandidate(sdp=...)`` string constructor
    with a structured dataclass, so passing an SDP string raises ``TypeError``.
    Android trickles its candidates (its answer SDP carries none), which meant
    every remote candidate was dropped and ICE never left ``connecting``.
    Parse the SDP ourselves and fill the structured fields.
    """
    raw = (data.get("sdp") or "").strip()
    if raw.startswith("candidate:"):
        raw = raw[len("candidate:"):]
    if not raw:
        return None
    mid = data.get("sdpMid")
    try:
        index = int(data.get("sdpMLineIndex"))
    except (TypeError, ValueError):
        index = 0
    try:
        from aioice import Candidate as _AioiceCandidate

        parsed = _AioiceCandidate.from_sdp(raw)
    except Exception:
        parsed = None
    if parsed is not None:
        return RTCIceCandidate(
            component=parsed.component,
            foundation=parsed.foundation,
            ip=parsed.host,
            port=parsed.port,
            priority=parsed.priority,
            protocol=parsed.transport,
            type=parsed.type,
            relatedAddress=parsed.related_address,
            relatedPort=parsed.related_port,
            tcpType=parsed.tcptype,
            sdpMid=mid,
            sdpMLineIndex=index,
        )
    # Fallback for older aiortc releases that parsed the SDP themselves.
    return RTCIceCandidate(sdp=raw, sdpMid=mid, sdpMLineIndex=index)


def _describe(description: Any, fallback_type: str) -> str:
    """Serialise a local session description including its ICE candidates."""
    sdp = getattr(description, "sdp", "") or ""
    kind = getattr(description, "type", "") or fallback_type
    return json.dumps({"type": kind, "sdp": sdp})


class _MicrophoneTrack(MediaStreamTrack):
    """20 ms int16 frames from the default input device.

    If no capture device is available the track emits silence instead of
    raising, so the peer connection still establishes and the remote side can
    be heard.
    """

    kind = "audio"

    def __init__(self, loop: asyncio.AbstractEventLoop) -> None:
        super().__init__()
        self._loop = loop
        self._queue: "asyncio.Queue[Any]" = asyncio.Queue(maxsize=25)
        self._stream = None
        self._pts = 0
        self._closed = False
        # Diagnostics: prove that captured audio actually reaches the encoder.
        self.frames_sent = 0
        self.bytes_sent = 0
        self.last_rms = 0.0
        self._start()

    def _start(self) -> None:
        if sd is None:
            return
        try:
            def callback(indata, frames, time_info, status) -> None:
                if self._closed:
                    return
                data = np.asarray(indata, dtype=np.int16)
                if data.ndim > 1:
                    data = data[:, 0]
                try:
                    self._loop.call_soon_threadsafe(self._offer, data.copy())
                except RuntimeError:
                    pass

            self._stream = sd.InputStream(
                samplerate=SAMPLE_RATE,
                channels=1,
                dtype="int16",
                blocksize=FRAME_SAMPLES,
                callback=callback,
            )
            self._stream.start()
        except Exception as exc:
            log.warning("microphone capture unavailable: %s", exc)
            self._stream = None

    def _offer(self, data) -> None:
        if self._closed:
            return
        if self._queue.full():
            try:
                self._queue.get_nowait()
            except Exception:
                pass
        try:
            self._queue.put_nowait(data)
        except Exception:
            pass

    async def recv(self):
        if self._closed:
            raise MediaStreamError
        try:
            data = await asyncio.wait_for(self._queue.get(), timeout=0.5)
        except asyncio.TimeoutError:
            data = np.zeros(FRAME_SAMPLES, dtype=np.int16)
        frame = av.AudioFrame(format="s16", layout="mono", samples=int(len(data)))
        frame.sample_rate = SAMPLE_RATE
        frame.planes[0].update(data.tobytes())
        frame.pts = self._pts
        frame.time_base = fractions.Fraction(1, SAMPLE_RATE)
        self._pts += len(data)
        self.frames_sent += 1
        self.bytes_sent += int(getattr(data, "nbytes", 0))
        if np is not None and len(data):
            try:
                self.last_rms = float(
                    np.sqrt(np.mean(np.square(data.astype(np.float64))))
                )
            except Exception:
                self.last_rms = 0.0
        return frame

    def stop(self) -> None:
        self._closed = True
        stream, self._stream = self._stream, None
        if stream is not None:
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass


class _Speaker:
    """Plays decoded remote audio on the default output device."""

    def __init__(self, loop: asyncio.AbstractEventLoop) -> None:
        self._loop = loop
        self._stream = None
        self._closed = False
        self._lock = threading.Lock()
        # Diagnostics: prove that decoded remote audio is actually played.
        self.frames_played = 0
        self.bytes_played = 0
        self.last_rms = 0.0
        if sd is None:
            return
        try:
            self._stream = sd.OutputStream(
                samplerate=SAMPLE_RATE,
                channels=1,
                dtype="int16",
            )
            self._stream.start()
        except Exception as exc:
            log.warning("speaker playback unavailable: %s", exc)
            self._stream = None

    async def play(self, frame) -> None:
        if self._closed or self._stream is None or np is None:
            return
        try:
            data = frame.to_ndarray()
        except Exception:
            return
        if data.dtype != np.int16:
            data = np.clip(data * 32768.0, -32768, 32767).astype(np.int16)
        if data.ndim > 1:
            data = data.mean(axis=0).astype(np.int16)
        if frame.sample_rate and int(frame.sample_rate) != SAMPLE_RATE:
            # Opus always decodes at 48 kHz; drop odd sources rather than
            # feeding the output device the wrong rate.
            return
        self.frames_played += 1
        self.bytes_played += int(data.nbytes)
        try:
            self.last_rms = float(np.sqrt(np.mean(np.square(data.astype(np.float64)))))
        except Exception:
            self.last_rms = 0.0
        try:
            await self._loop.run_in_executor(None, self._write, data.tobytes())
        except Exception:
            pass

    def _write(self, data: bytes) -> None:
        with self._lock:
            stream = self._stream
        if stream is None or self._closed:
            return
        try:
            stream.write(data)
        except Exception:
            pass

    def stop(self) -> None:
        self._closed = True
        with self._lock:
            stream, self._stream = self._stream, None
        if stream is not None:
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass


class CallMediaSession:
    """One peer connection plus its microphone/speaker, driven from Tk."""

    def __init__(self, on_ice: Optional[Callable[[Dict[str, Any]], None]] = None) -> None:
        if not available():
            raise RuntimeError(unavailable_reason())
        self._on_ice = on_ice
        self._loop = asyncio.new_event_loop()
        self._thread: Optional[threading.Thread] = None
        self._pc: Optional[RTCPeerConnection] = None
        self._mic: Optional[_MicrophoneTrack] = None
        self._speaker: Optional[_Speaker] = None
        self._remote_desc_set = False
        self._pending_remote: List[Dict[str, Any]] = []
        self._closed = False
        self._state = "new"
        self._start_loop()
        self._run(self._create_pc(), timeout=15)

    # -- loop plumbing -----------------------------------------------------

    def _start_loop(self) -> None:
        ready = threading.Event()

        def runner() -> None:
            asyncio.set_event_loop(self._loop)
            ready.set()
            self._loop.run_forever()

        self._thread = threading.Thread(
            target=runner, name="freetime-call-media", daemon=True
        )
        self._thread.start()
        ready.wait(5)

    def _run(self, coro, timeout: float = 20):
        future = asyncio.run_coroutine_threadsafe(coro, self._loop)
        return future.result(timeout)

    # -- peer connection ---------------------------------------------------

    async def _create_pc(self) -> None:
        ice_servers = []
        for entry in ICE_SERVERS:
            if isinstance(entry, str):
                ice_servers.append(RTCIceServer(urls=entry))
            elif isinstance(entry, dict):
                ice_servers.append(
                    RTCIceServer(
                        urls=entry.get("urls"),
                        username=entry.get("username"),
                        credential=entry.get("credential"),
                    )
                )
        config = RTCConfiguration(iceServers=ice_servers)
        pc = RTCPeerConnection(config)
        self._pc = pc

        @pc.on("icecandidate")
        def _on_ice(candidate) -> None:
            # aiortc 1.16 puts candidates in localDescription.sdp and never
            # fires this event; keep the hook for older/newer releases.
            if candidate is None or self._closed:
                return
            handler = self._on_ice
            if handler is None:
                return
            try:
                handler(
                    {
                        "sdp": candidate.sdp,
                        "sdpMid": candidate.sdpMid,
                        "sdpMLineIndex": candidate.sdpMLineIndex,
                    }
                )
            except Exception:
                log.exception("ICE handler failed")

        @pc.on("track")
        def _on_track(track) -> None:
            if track.kind != "audio":
                return
            if self._speaker is None:
                self._speaker = _Speaker(self._loop)
            asyncio.ensure_future(self._consume(track))

        @pc.on("connectionstatechange")
        def _on_state() -> None:
            try:
                self._state = pc.connectionState
            except Exception:
                return
            log.info("call media state: %s", self._state)

    async def _consume(self, track) -> None:
        speaker = self._speaker
        if speaker is None:
            speaker = self._speaker = _Speaker(self._loop)
        while not self._closed:
            try:
                frame = await track.recv()
            except MediaStreamError:
                break
            except Exception:
                log.exception("audio receive failed")
                break
            await speaker.play(frame)

    def _add_microphone(self) -> None:
        if self._mic is None:
            self._mic = _MicrophoneTrack(self._loop)
            self._pc.addTrack(self._mic)

    # -- signalling --------------------------------------------------------

    def set_ice_handler(self, handler: Optional[Callable[[Dict[str, Any]], None]]) -> None:
        self._on_ice = handler

    async def _create_offer(self) -> str:
        self._add_microphone()
        offer = await self._pc.createOffer()
        await self._pc.setLocalDescription(offer)
        # aiortc 1.16 gathers during setLocalDescription and writes the ICE
        # candidates into localDescription.sdp; it no longer emits the
        # "icecandidate" event.  Return the gathered description, otherwise the
        # remote side receives an offer with no candidates and ICE never
        # completes.
        return _describe(self._pc.localDescription, "offer")

    def create_offer(self) -> str:
        return self._run(self._create_offer())

    async def _create_answer(self, offer: Any) -> str:
        self._add_microphone()
        sdp = _extract_sdp(offer)
        if not sdp:
            raise ValueError("remote offer has no SDP")
        await self._pc.setRemoteDescription(
            RTCSessionDescription(sdp=sdp, type="offer")
        )
        self._remote_desc_set = True
        await self._flush_remote()
        answer = await self._pc.createAnswer()
        await self._pc.setLocalDescription(answer)
        return _describe(self._pc.localDescription, "answer")

    def create_answer(self, offer: Any) -> str:
        return self._run(self._create_answer(offer))

    async def _set_remote_answer(self, answer: Any) -> None:
        sdp = _extract_sdp(answer)
        if not sdp:
            return
        await self._pc.setRemoteDescription(
            RTCSessionDescription(sdp=sdp, type="answer")
        )
        self._remote_desc_set = True
        await self._flush_remote()

    def set_remote_answer(self, answer: Any) -> None:
        self._run(self._set_remote_answer(answer))

    async def _add_candidate(self, data: Dict[str, Any]) -> None:
        if not self._remote_desc_set:
            self._pending_remote.append(data)
            return
        try:
            candidate = _rtc_candidate(data)
            if candidate is None:
                log.debug("ignoring empty ICE candidate %r", data)
                return
            await self._pc.addIceCandidate(candidate)
        except Exception:
            log.debug("ignoring ICE candidate %r", data, exc_info=True)

    async def _flush_remote(self) -> None:
        pending, self._pending_remote = self._pending_remote, []
        for data in pending:
            await self._add_candidate(data)

    def add_ice_candidate(self, candidate: Any) -> None:
        data = _candidate_dict(candidate)
        if data is None or self._closed:
            return
        self._run(self._add_candidate(data), timeout=10)

    @property
    def state(self) -> str:
        return self._state

    @property
    def has_remote_description(self) -> bool:
        return self._remote_desc_set

    def stats(self) -> Dict[str, Any]:
        """Snapshot of media counters for diagnostics and support logs.

        Combines the RTP counters reported by aiortc with the local capture and
        playback counters, which makes it obvious whether audio is flowing in
        both directions or only in one.
        """
        info: Dict[str, Any] = {"state": self._state}
        mic = self._mic
        if mic is not None:
            info["mic_frames"] = mic.frames_sent
            info["mic_bytes"] = mic.bytes_sent
            info["mic_rms"] = round(mic.last_rms, 1)
        speaker = self._speaker
        if speaker is not None:
            info["speaker_frames"] = speaker.frames_played
            info["speaker_bytes"] = speaker.bytes_played
            info["speaker_rms"] = round(speaker.last_rms, 1)
        pc = self._pc
        if pc is None or self._closed:
            return info
        try:
            report = self._run(pc.getStats(), timeout=5)
        except Exception as exc:
            info["stats_error"] = str(exc)
            return info
        for entry in report.values():
            if entry.type == "inbound-rtp" and entry.kind == "audio":
                info["inbound_packets"] = entry.packetsReceived
                info["inbound_lost"] = entry.packetsLost
                info["inbound_jitter"] = entry.jitter
            elif entry.type == "outbound-rtp" and entry.kind == "audio":
                info["outbound_packets"] = entry.packetsSent
                info["outbound_bytes"] = entry.bytesSent
        return info

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        mic, self._mic = self._mic, None
        if mic is not None:
            try:
                mic.stop()
            except Exception:
                pass
        speaker, self._speaker = self._speaker, None
        if speaker is not None:
            try:
                speaker.stop()
            except Exception:
                pass
        pc, self._pc = self._pc, None
        if pc is not None:
            try:
                self._run(pc.close(), timeout=8)
            except Exception:
                log.debug("peer connection close failed", exc_info=True)
        try:
            self._run(self._shutdown(), timeout=5)
        except Exception:
            pass
        try:
            self._loop.call_soon_threadsafe(self._loop.stop)
        except Exception:
            pass
        thread = self._thread
        if thread is not None and thread.is_alive():
            thread.join(timeout=3)

    async def _shutdown(self) -> None:
        """Cancel aiortc's background tasks before the loop is stopped."""
        current = asyncio.current_task()
        tasks = [t for t in asyncio.all_tasks(self._loop) if t is not current]
        for task in tasks:
            task.cancel()
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
        try:
            await asyncio.wait_for(self._loop.shutdown_default_executor(), timeout=2)
        except Exception:
            pass
