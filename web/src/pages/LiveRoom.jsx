import React, { useState, useEffect, useRef, useCallback } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import api, { WS_URL, TOKEN_KEY, USER_KEY } from '../api/client';
import { StompClient } from '../api/realtime';
import {
  Video, Mic, MicOff, VideoOff, PhoneOff, MessageSquare,
  Users, Sparkles, Send, Globe, Radio, Subtitles, Disc, CheckCircle2, WifiOff
} from 'lucide-react';

const CAPTION_LIMIT = 4;
const CHAT_LIMIT = 200;

const formatClock = (value) => {
  const date = value ? new Date(value) : new Date();
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
};

const formatDuration = (totalSeconds) => {
  const mins = Math.floor(totalSeconds / 60);
  const secs = totalSeconds % 60;
  return `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
};

const initialsOf = (name) =>
  (name || '?')
    .split(' ')
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part[0].toUpperCase())
    .join('');

export default function LiveRoom() {
  const { id } = useParams();
  const navigate = useNavigate();

  const storedUser = (() => {
    try {
      return JSON.parse(localStorage.getItem(USER_KEY) || 'null');
    } catch {
      return null;
    }
  })();
  const currentUserId = storedUser?.id ?? null;
  const currentUserName = storedUser?.name || storedUser?.email || 'You';

  const [meetingId, setMeetingId] = useState(null);
  const [meetingTitle, setMeetingTitle] = useState('Intelligent Meeting Room');
  const [participants, setParticipants] = useState([]);

  const [micOn, setMicOn] = useState(false);
  const [cameraOn, setCameraOn] = useState(false);
  const [subtitlesOn, setSubtitlesOn] = useState(true);
  const [chatOpen, setChatOpen] = useState(true);
  const [participantsOpen, setParticipantsOpen] = useState(false);
  const [connected, setConnected] = useState(false);
  const [connectionError, setConnectionError] = useState(null);

  const [isRecording, setIsRecording] = useState(false);
  const [recordingId, setRecordingId] = useState(null);
  const [recordDuration, setRecordDuration] = useState(0);
  const [recordNotice, setRecordNotice] = useState(null);

  const [representative, setRepresentative] = useState(null);
  const [aiSpeaking, setAiSpeaking] = useState(false);
  const [aiSpeechText, setAiSpeechText] = useState('');
  const [aiOwner, setAiOwner] = useState('AI Representative');

  const [chatMessages, setChatMessages] = useState([]);
  const [inputMsg, setInputMsg] = useState('');
  const [liveCaptions, setLiveCaptions] = useState([]);
  const [leaving, setLeaving] = useState(false);

  const stompRef = useRef(null);
  const localVideoRef = useRef(null);
  const mediaStreamRef = useRef(null);
  const mediaRecorderRef = useRef(null);
  const recordedChunksRef = useRef([]);
  const recordingIntervalRef = useRef(null);
  const chatEndRef = useRef(null);
  const seenMessageIdsRef = useRef(new Set());

  const resolveMeetingId = useCallback(async () => {
    if (id && !Number.isNaN(Number(id))) return Number(id);
    try {
      const res = await api.get('/meetings');
      const list = Array.isArray(res.data) ? res.data : res.data?.content || [];
      const found = list.find((m) => m.meetingCode === id || String(m.id) === String(id));
      return found ? found.id : null;
    } catch {
      return null;
    }
  }, [id]);

  const pushChatMessage = useCallback((msg) => {
    if (!msg) return;
    if (msg.messageId) {
      if (seenMessageIdsRef.current.has(msg.messageId)) return;
      seenMessageIdsRef.current.add(msg.messageId);
    }
    setChatMessages((prev) => {
      const next = [...prev, msg];
      return next.length > CHAT_LIMIT ? next.slice(next.length - CHAT_LIMIT) : next;
    });
  }, []);

  // Load meeting metadata, roster and chat history.
  useEffect(() => {
    let cancelled = false;

    const bootstrap = async () => {
      const numericId = await resolveMeetingId();
      if (cancelled || !numericId) {
        if (!cancelled) setConnectionError('Unable to resolve this meeting.');
        return;
      }
      setMeetingId(numericId);

      try {
        const [meetingRes, participantsRes, chatRes] = await Promise.all([
          api.get(`/meetings/${numericId}`),
          api.get(`/meetings/${numericId}/participants`),
          api.get(`/meetings/${numericId}/messages`, { params: { page: 0, size: 50 } }),
        ]);
        if (cancelled) return;

        setMeetingTitle(meetingRes.data?.title || 'Intelligent Meeting Room');
        setParticipants(Array.isArray(participantsRes.data) ? participantsRes.data : []);
        const history = chatRes.data?.content || [];
        history.forEach((m) => pushChatMessage({
          messageId: m.messageId,
          sender: m.senderName || 'Participant',
          text: m.message,
          time: formatClock(m.sentAt),
        }));
      } catch (err) {
        if (!cancelled) {
          setConnectionError(err.response?.data?.message || 'Unable to load meeting data.');
        }
      }

      try {
        const repRes = await api.get(`/meetings/${numericId}/representatives`);
        if (!cancelled && repRes.data) {
          setRepresentative(repRes.data);
          setAiOwner(repRes.data.ownerName || `Owner #${repRes.data.ownerId}`);
        }
      } catch {
        // No AI representative configured for this meeting — the panel stays idle.
      }
    };

    bootstrap();
    return () => {
      cancelled = true;
    };
  }, [resolveMeetingId, pushChatMessage]);

  // Live channel: chat, transcript captions and translations.
  useEffect(() => {
    if (!meetingId) return undefined;
    const token = localStorage.getItem(TOKEN_KEY);
    if (!token) {
      setConnectionError('Your session expired. Please sign in again.');
      return undefined;
    }

    const client = new StompClient(WS_URL, {
      token,
      onConnect: () => {
        setConnected(true);
        setConnectionError(null);
      },
      onError: (message) => setConnectionError(message),
      onClose: () => setConnected(false),
    });
    stompRef.current = client;

    client.subscribe(`/topic/meetings/${meetingId}/chat`, (payload) => {
      if (!payload) return;
      if (payload.type === 'SYSTEM_DISCLOSURE') {
        pushChatMessage({
          sender: 'System',
          text: payload.message,
          time: formatClock(),
        });
        return;
      }
      pushChatMessage({
        messageId: payload.messageId,
        sender: payload.senderName || 'Participant',
        text: payload.message ?? payload.text,
        time: formatClock(payload.sentAt),
      });
    });

    client.subscribe(`/topic/meetings/${meetingId}/transcript`, (payload) => {
      if (!payload || !payload.text) return;
      setLiveCaptions((prev) => {
        const next = [...prev, { speaker: payload.speaker || 'Speaker', text: payload.text }];
        return next.length > CAPTION_LIMIT ? next.slice(next.length - CAPTION_LIMIT) : next;
      });
    });

    client.subscribe(`/topic/meetings/${meetingId}/translations/en`, (payload) => {
      if (!payload?.translatedText) return;
      setLiveCaptions((prev) => {
        const next = [...prev, { speaker: payload.speaker || 'Speaker', text: payload.translatedText }];
        return next.length > CAPTION_LIMIT ? next.slice(next.length - CAPTION_LIMIT) : next;
      });
    });

    client.connect();

    return () => {
      client.disconnect();
      stompRef.current = null;
      setConnected(false);
    };
  }, [meetingId, pushChatMessage]);

  // Local camera preview (real getUserMedia stream, released on toggle/unmount).
  useEffect(() => {
    let cancelled = false;

    const stopStream = () => {
      mediaStreamRef.current?.getTracks().forEach((track) => track.stop());
      mediaStreamRef.current = null;
      if (localVideoRef.current) localVideoRef.current.srcObject = null;
    };

    const startStream = async () => {
      try {
        const stream = await navigator.mediaDevices.getUserMedia({ video: true, audio: true });
        if (cancelled) {
          stream.getTracks().forEach((track) => track.stop());
          return;
        }
        mediaStreamRef.current = stream;
        stream.getVideoTracks().forEach((track) => { track.enabled = cameraOn; });
        stream.getAudioTracks().forEach((track) => { track.enabled = micOn; });
        if (localVideoRef.current) {
          localVideoRef.current.srcObject = stream;
          await localVideoRef.current.play().catch(() => {});
        }
      } catch {
        setCameraOn(false);
        setMicOn(false);
      }
    };

    if (cameraOn || micOn) {
      startStream();
    } else {
      stopStream();
    }

    return () => {
      cancelled = true;
    };
  }, [cameraOn, micOn]);

  useEffect(() => {
    mediaStreamRef.current?.getVideoTracks().forEach((track) => { track.enabled = cameraOn; });
    mediaStreamRef.current?.getAudioTracks().forEach((track) => { track.enabled = micOn; });
  }, [cameraOn, micOn]);

  useEffect(() => () => {
    mediaStreamRef.current?.getTracks().forEach((track) => track.stop());
    if (recordingIntervalRef.current) clearInterval(recordingIntervalRef.current);
  }, []);

  useEffect(() => {
    chatEndRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [chatMessages]);

  const speak = useCallback((text, ownerName) => {
    if (!text) return;
    setAiSpeechText(text);
    setAiOwner(ownerName);
    setAiSpeaking(true);

    if (!('speechSynthesis' in window)) {
      setAiSpeaking(false);
      return;
    }
    window.speechSynthesis.cancel();
    const utterance = new SpeechSynthesisUtterance(text);
    utterance.rate = 1.0;
    utterance.onend = () => setAiSpeaking(false);
    utterance.onerror = () => setAiSpeaking(false);
    window.speechSynthesis.speak(utterance);
  }, []);

  const askRepresentative = useCallback(async (query) => {
    if (!representative?.id || !meetingId) return;
    try {
      const res = await api.post(`/meetings/${meetingId}/representatives/${representative.id}/speak`, {
        query,
        language: 'en',
      });
      if (res.data?.spokenText) {
        speak(res.data.spokenText, res.data.ownerName || aiOwner);
      }
    } catch (err) {
      setRecordNotice(err.response?.data?.message || 'AI representative is unavailable right now.');
      setTimeout(() => setRecordNotice(null), 4000);
    }
  }, [representative, meetingId, speak, aiOwner]);

  const handleSendMessage = async (e) => {
    e.preventDefault();
    const query = inputMsg.trim();
    if (!query || !meetingId) return;

    setInputMsg('');
    try {
      const res = await api.post(`/meetings/${meetingId}/messages`, { message: query });
      // The server broadcasts to the room; replay locally only if the socket is down.
      if (!connected && res.data) {
        pushChatMessage({
          messageId: res.data.messageId,
          sender: res.data.senderName || currentUserName,
          text: res.data.message,
          time: formatClock(res.data.sentAt),
        });
      }
    } catch (err) {
      setRecordNotice(err.response?.data?.message || 'Message could not be delivered.');
      setTimeout(() => setRecordNotice(null), 4000);
    }

    const lower = query.toLowerCase();
    const mentionsRep = representative
      && (lower.includes('@ai') || lower.includes('@proxy') || lower.includes(aiOwner.toLowerCase()));
    if (mentionsRep) {
      askRepresentative(query);
    }
  };

  const startLiveRecording = async () => {
    if (!meetingId) return;
    try {
      const res = await api.post(`/meetings/${meetingId}/recordings/start`);
      setRecordingId(res.data.id);

      const stream = mediaStreamRef.current?.clone() || await navigator.mediaDevices.getUserMedia({ audio: true });
      recordedChunksRef.current = [];
      const recorder = new MediaRecorder(stream);
      recorder.ondataavailable = (event) => {
        if (event.data && event.data.size > 0) recordedChunksRef.current.push(event.data);
      };
      recorder.start(1000);
      mediaRecorderRef.current = recorder;

      setIsRecording(true);
      setRecordDuration(0);
      if (recordingIntervalRef.current) clearInterval(recordingIntervalRef.current);
      recordingIntervalRef.current = setInterval(() => setRecordDuration((prev) => prev + 1), 1000);
      setRecordNotice('Meeting recording initiated');
      setTimeout(() => setRecordNotice(null), 3500);
    } catch (err) {
      setRecordNotice(err.response?.data?.message || 'Could not start recording.');
      setTimeout(() => setRecordNotice(null), 4500);
    }
  };

  const stopLiveRecording = async () => {
    if (!meetingId) return;
    try {
      if (recordingIntervalRef.current) clearInterval(recordingIntervalRef.current);
      setIsRecording(false);

      if (mediaRecorderRef.current && mediaRecorderRef.current.state !== 'inactive') {
        mediaRecorderRef.current.stop();
      }

      if (!recordingId) return;
      await api.post(`/meetings/${meetingId}/recordings/${recordingId}/stop`);
      setRecordNotice('Saving recording & uploading for AI intelligence...');

      const chunks = recordedChunksRef.current || [];
      if (chunks.length > 0) {
        const blob = new Blob(chunks, { type: 'audio/webm' });
        const file = new File([blob], `recording_${meetingId}_${recordingId}.webm`, { type: 'audio/webm' });
        const formData = new FormData();
        formData.append('file', file);
        await api.post(`/meetings/${meetingId}/recordings/${recordingId}/upload`, formData, {
          headers: { 'Content-Type': 'multipart/form-data' },
        });
        setRecordNotice('Recording saved & queued for transcription.');
      }
      setTimeout(() => setRecordNotice(null), 5000);
    } catch (err) {
      setRecordNotice(err.response?.data?.message || 'Could not stop recording.');
      setTimeout(() => setRecordNotice(null), 4500);
    }
  };

  const leaveRoom = async () => {
    setLeaving(true);
    try {
      if (isRecording) await stopLiveRecording();
    } finally {
      stompRef.current?.disconnect();
      navigate('/dashboard');
    }
  };

  const remoteParticipants = participants.filter((p) => p.userId !== currentUserId);
  const latestCaption = liveCaptions[liveCaptions.length - 1];

  return (
    <div className="h-[calc(100vh-100px)] flex flex-col space-y-4">
      <div className="glass-panel rounded-2xl p-4 border border-white/10 flex items-center justify-between">
        <div className="flex items-center gap-3">
          <div className="flex items-center gap-2 px-3 py-1 rounded-full bg-rose-500/10 border border-rose-500/30 text-rose-400 text-xs font-bold">
            <Radio className="w-3.5 h-3.5" />
            <span>LIVE SESSION #{meetingId ?? id}</span>
          </div>
          <h2 className="text-base font-bold text-white hidden sm:block">{meetingTitle}</h2>
          {!connected && (
            <span className="flex items-center gap-1 text-[11px] text-amber-400">
              <WifiOff className="w-3.5 h-3.5" />
              <span>reconnecting</span>
            </span>
          )}
        </div>

        <div className="flex items-center gap-2">
          {isRecording && (
            <button
              type="button"
              onClick={stopLiveRecording}
              title="Click to stop recording"
              className="flex items-center gap-2 px-3 py-1.5 rounded-full bg-rose-500/20 border border-rose-500/50 text-rose-400 text-xs font-black cursor-pointer hover:bg-rose-500/30 transition-all"
            >
              <span className="w-2.5 h-2.5 rounded-full bg-rose-500 animate-ping inline-block" />
              <span>REC {formatDuration(recordDuration)}</span>
            </button>
          )}

          <button
            type="button"
            onClick={() => setSubtitlesOn(!subtitlesOn)}
            className={`py-2 px-3.5 rounded-xl text-xs font-semibold flex items-center gap-2 transition-all cursor-pointer ${
              subtitlesOn ? 'bg-indigo-600/30 text-indigo-300 border border-indigo-500/30' : 'bg-slate-800 text-slate-400'
            }`}
          >
            <Subtitles className="w-4 h-4" />
            <span className="hidden sm:inline">AI Captions</span>
          </button>

          <button
            type="button"
            onClick={() => { setParticipantsOpen(!participantsOpen); setChatOpen(false); }}
            className={`py-2 px-3.5 rounded-xl text-xs font-semibold flex items-center gap-2 transition-all cursor-pointer ${
              participantsOpen ? 'bg-emerald-600/30 text-emerald-300 border border-emerald-500/30' : 'bg-slate-800 text-slate-400'
            }`}
          >
            <Users className="w-4 h-4" />
            <span className="hidden sm:inline">{participants.length} People</span>
          </button>

          <button
            type="button"
            onClick={() => { setChatOpen(!chatOpen); setParticipantsOpen(false); }}
            className={`py-2 px-3.5 rounded-xl text-xs font-semibold flex items-center gap-2 transition-all cursor-pointer ${
              chatOpen ? 'bg-cyan-600/30 text-cyan-300 border border-cyan-500/30' : 'bg-slate-800 text-slate-400'
            }`}
          >
            <MessageSquare className="w-4 h-4" />
            <span className="hidden sm:inline">Chat</span>
          </button>
        </div>
      </div>

      <div className="flex-1 flex gap-4 overflow-hidden">
        <div className="flex-1 glass-panel rounded-2xl border border-white/10 p-4 flex flex-col justify-between relative overflow-hidden bg-slate-950">
          {recordNotice && (
            <div className="absolute top-4 left-1/2 -translate-x-1/2 z-20 px-4 py-2 rounded-xl bg-slate-900/95 border border-cyan-500/40 text-cyan-300 text-xs font-semibold shadow-2xl flex items-center gap-2 backdrop-blur-md">
              <CheckCircle2 className="w-4 h-4 text-cyan-400" />
              <span>{recordNotice}</span>
            </div>
          )}

          <div className="flex-1 grid grid-cols-1 sm:grid-cols-2 gap-4 items-center justify-center p-4">
            <div className="relative w-full h-full min-h-[220px] rounded-2xl bg-slate-900 border border-white/10 flex items-center justify-center overflow-hidden shadow-2xl">
              {cameraOn ? (
                <video
                  ref={localVideoRef}
                  autoPlay
                  playsInline
                  muted
                  className="absolute inset-0 w-full h-full object-cover"
                />
              ) : (
                <div className="absolute inset-0 bg-gradient-to-tr from-slate-900 via-indigo-950 to-slate-900 flex flex-col items-center justify-center text-center p-6">
                  <div className="w-20 h-20 rounded-full bg-indigo-500/20 border-2 border-indigo-400 flex items-center justify-center font-bold text-2xl text-white mb-3">
                    {initialsOf(currentUserName)}
                  </div>
                  <p className="text-sm font-semibold text-white">{currentUserName} (You)</p>
                  <p className="text-xs text-indigo-400">Camera off</p>
                </div>
              )}

              <div className="absolute bottom-3 left-3 bg-slate-950/80 px-3 py-1 rounded-lg border border-white/10 text-xs text-white font-medium flex items-center gap-2">
                <span>You</span>
                {!micOn && <MicOff className="w-3.5 h-3.5 text-rose-400" />}
              </div>
            </div>

            <div className={`relative w-full h-full min-h-[220px] rounded-2xl bg-slate-900 border transition-all duration-300 flex items-center justify-center overflow-hidden shadow-2xl ${
              aiSpeaking ? 'border-cyan-400 ring-2 ring-cyan-400/50' : 'border-violet-500/30'
            }`}>
              <div className="absolute inset-0 bg-gradient-to-tr from-slate-950 via-violet-950/40 to-slate-950 flex flex-col items-center justify-center text-center p-6">
                <div className={`w-20 h-20 rounded-full flex items-center justify-center mb-3 transition-all duration-300 ${
                  aiSpeaking
                    ? 'bg-cyan-500/30 border-2 border-cyan-400 text-cyan-300 ring-8 ring-cyan-500/20 scale-110'
                    : 'bg-violet-500/20 border-2 border-violet-400 text-violet-300'
                }`}>
                  {aiSpeaking ? <Radio className="w-10 h-10 animate-pulse" /> : <Sparkles className="w-10 h-10" />}
                </div>
                <p className="text-sm font-semibold text-white">
                  {representative ? `AI Proxy — ${aiOwner}` : 'No AI Proxy configured'}
                </p>
                <p className={`text-xs font-medium ${aiSpeaking ? 'text-cyan-300 font-bold' : 'text-violet-400'}`}>
                  {aiSpeaking
                    ? `Speaking for ${aiOwner}...`
                    : representative
                      ? `Status: ${representative.status}`
                      : 'Configure one from the meeting page'}
                </p>
                {aiSpeaking && aiSpeechText && (
                  <div className="mt-2 max-w-[280px] px-3 py-1.5 rounded-lg bg-cyan-950/80 border border-cyan-500/40 text-[11px] text-cyan-200 line-clamp-2 italic">
                    "{aiSpeechText}"
                  </div>
                )}
              </div>

              <div className="absolute bottom-3 left-3 bg-violet-950/90 px-3 py-1 rounded-lg border border-violet-500/30 text-xs text-violet-200 font-medium flex items-center gap-2">
                <Radio className={`w-3 h-3 ${aiSpeaking ? 'text-cyan-400 animate-ping' : 'text-emerald-400'}`} />
                <span>{aiSpeaking ? 'Live Voice Active' : representative?.status === 'ACTIVE' ? 'AI Agent Ready' : 'AI Agent Idle'}</span>
              </div>
            </div>
          </div>

          {subtitlesOn && (
            <div className="w-full bg-slate-900/90 border border-white/10 backdrop-blur-md p-3.5 rounded-xl mb-4 space-y-1 text-center shadow-lg">
              <span className="text-[10px] font-bold text-indigo-400 uppercase tracking-widest block">Live AI Subtitle Subsystem</span>
              <p className="text-sm text-slate-100 font-medium">
                {latestCaption ? `${latestCaption.speaker}: "${latestCaption.text}"` : 'Waiting for live transcription...'}
              </p>
            </div>
          )}

          <div className="flex items-center justify-center gap-4 py-3 bg-slate-900/90 border border-white/10 rounded-2xl px-6">
            <button
              type="button"
              onClick={() => setMicOn(!micOn)}
              className={`p-3.5 rounded-xl transition-all cursor-pointer ${
                micOn ? 'bg-slate-800 text-white hover:bg-slate-700' : 'bg-rose-600 text-white shadow-lg shadow-rose-600/30'
              }`}
            >
              {micOn ? <Mic className="w-5 h-5" /> : <MicOff className="w-5 h-5" />}
            </button>

            <button
              type="button"
              onClick={() => setCameraOn(!cameraOn)}
              className={`p-3.5 rounded-xl transition-all cursor-pointer ${
                cameraOn ? 'bg-slate-800 text-white hover:bg-slate-700' : 'bg-rose-600 text-white shadow-lg shadow-rose-600/30'
              }`}
            >
              {cameraOn ? <Video className="w-5 h-5" /> : <VideoOff className="w-5 h-5" />}
            </button>

            <button
              type="button"
              onClick={isRecording ? stopLiveRecording : startLiveRecording}
              title={isRecording ? 'Stop Live Recording' : 'Start Live Recording'}
              className={`p-3.5 rounded-xl transition-all cursor-pointer ${
                isRecording
                  ? 'bg-rose-600 text-white shadow-lg shadow-rose-600/50 ring-2 ring-rose-400'
                  : 'bg-slate-800 text-white hover:bg-slate-700'
              }`}
            >
              <Disc className={`w-5 h-5 ${isRecording ? 'animate-spin' : ''}`} />
            </button>

            <button
              type="button"
              onClick={leaveRoom}
              disabled={leaving}
              className="py-3 px-6 rounded-xl bg-rose-600 hover:bg-rose-500 text-white font-bold text-sm flex items-center gap-2 shadow-lg shadow-rose-600/30 transition-all cursor-pointer disabled:opacity-60"
            >
              <PhoneOff className="w-5 h-5" />
              <span>Leave Room</span>
            </button>
          </div>
        </div>

        {participantsOpen && (
          <div className="w-80 glass-panel rounded-2xl border border-white/10 p-4 flex flex-col gap-3 hidden md:flex shrink-0">
            <div className="flex items-center justify-between border-b border-white/10 pb-3">
              <h3 className="font-bold text-white text-sm flex items-center gap-2">
                <Users className="w-4 h-4 text-emerald-400" />
                <span>Participants</span>
              </h3>
              <span className="text-xs text-slate-400">{participants.length}</span>
            </div>
            <div className="flex-1 overflow-y-auto space-y-2 pr-1">
              {participants.length === 0 && (
                <p className="text-xs text-slate-500">No participants have joined yet.</p>
              )}
              {participants.map((p) => (
                <div key={p.id} className="p-3 rounded-xl bg-slate-900/90 border border-white/5 flex items-center gap-3">
                  <div className="w-9 h-9 rounded-full bg-indigo-500/20 border border-indigo-400/40 flex items-center justify-center text-[11px] font-bold text-indigo-200">
                    {initialsOf(p.name)}
                  </div>
                  <div className="min-w-0">
                    <p className="text-xs font-semibold text-white truncate">{p.name}</p>
                    <p className="text-[11px] text-slate-400">{p.role} · {p.status}</p>
                  </div>
                </div>
              ))}
              {remoteParticipants.length > 0 && (
                <p className="text-[11px] text-slate-500 pt-2 leading-relaxed">
                  Remote audio/video streams are delivered by the LiveKit SFU. The web client joins the room via
                  the media token; this roster reflects live backend participation.
                </p>
              )}
            </div>
          </div>
        )}

        {chatOpen && (
          <div className="w-80 glass-panel rounded-2xl border border-white/10 p-4 flex flex-col justify-between hidden md:flex shrink-0">
            <div className="space-y-4 flex-1 flex flex-col">
              <div className="flex items-center justify-between border-b border-white/10 pb-3">
                <h3 className="font-bold text-white text-sm flex items-center gap-2">
                  <MessageSquare className="w-4 h-4 text-cyan-400" />
                  <span>In-Meeting Live Chat</span>
                </h3>
                <Globe className={`w-3.5 h-3.5 ${connected ? 'text-emerald-400' : 'text-slate-600'}`} />
              </div>

              <div className="flex-1 overflow-y-auto space-y-3 pr-1 max-h-[420px]">
                {chatMessages.length === 0 && (
                  <p className="text-xs text-slate-500">No messages yet. Say hello.</p>
                )}
                {chatMessages.map((msg, index) => (
                  <div key={msg.messageId ?? `local-${index}`} className="p-3 rounded-xl bg-slate-900/90 border border-white/5 space-y-1">
                    <div className="flex items-center justify-between text-[11px] text-slate-400">
                      <span className={`font-semibold ${msg.sender === 'System' ? 'text-amber-400' : 'text-indigo-400'}`}>{msg.sender}</span>
                      <span>{msg.time}</span>
                    </div>
                    <p className="text-xs text-slate-200 leading-relaxed">{msg.text}</p>
                  </div>
                ))}
                <div ref={chatEndRef} />
              </div>
            </div>

            <form onSubmit={handleSendMessage} className="flex gap-2 pt-3 border-t border-white/10">
              <input
                type="text"
                value={inputMsg}
                onChange={(e) => setInputMsg(e.target.value)}
                placeholder="Type a message... (@ai to ask the proxy)"
                className="flex-1 px-3.5 py-2.5 rounded-xl bg-slate-900 border border-white/10 text-white text-xs focus:outline-none focus:border-cyan-500"
              />
              <button
                type="submit"
                className="p-2.5 rounded-xl bg-cyan-600 hover:bg-cyan-500 text-white transition-all cursor-pointer"
              >
                <Send className="w-4 h-4" />
              </button>
            </form>
          </div>
        )}
      </div>

      {connectionError && (
        <div className="px-4 py-2 rounded-xl bg-amber-500/10 border border-amber-500/30 text-amber-300 text-xs">
          {connectionError}
        </div>
      )}
    </div>
  );
}
