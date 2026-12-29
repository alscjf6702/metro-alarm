package com.mincheol.metrobusalarm.core;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;

/**
 * 이어폰 최적화 알림 재생기:
 * AudioFocus ducking(음악·영상 볼륨 잠깐 줄임) + 한국어 TTS + 알림음 + 진동.
 */
public class AudioAlertPlayer {
    private final Context ctx;
    private final AudioManager audioManager;
    private final Vibrator vibrator;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingText = null;
    private ToneGenerator tone;
    private AudioFocusRequest focusRequest;
    private final AudioManager.OnAudioFocusChangeListener focusListener =
            new AudioManager.OnAudioFocusChangeListener() {
                @Override
                public void onAudioFocusChange(int focusChange) {
                }
            };

    public AudioAlertPlayer(Context context) {
        ctx = context.getApplicationContext();
        audioManager = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        try {
            tts = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(int status) {
                    if (status == TextToSpeech.SUCCESS) {
                        try {
                            tts.setLanguage(Locale.KOREAN);
                            tts.setSpeechRate(1.0f);
                        } catch (Exception ignored) {
                        }
                        ttsReady = true;
                        if (pendingText != null) {
                            String t = pendingText;
                            pendingText = null;
                            speakNow(t);
                        }
                    }
                }
            });
        } catch (Exception e) {
            tts = null;
        }
        try {
            tone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85);
        } catch (Exception e) {
            tone = null;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
        }
    }

    /** 블루투스 A2DP/SCO · 유선 · USB 이어폰 연결 여부. */
    public static boolean isHeadphonesConnected(Context context) {
        AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        if (devices == null) return false;
        for (AudioDeviceInfo d : devices) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET
                    || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                    || t == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                return true;
            }
        }
        return false;
    }

    /**
     * 알림 재생.
     * @param speech                TTS 문구
     * @param ttsOn                 이어폰 TTS 음성 안내 ON/OFF
     * @param repeatVibrate         반복 진동 ON/OFF
     * @param soundWithoutEarphones 이어폰 미연결 시에도 소리 안내 ON/OFF
     */
    public void play(String speech, boolean ttsOn, boolean repeatVibrate, boolean soundWithoutEarphones) {
        boolean earphones = isHeadphonesConnected(ctx);
        boolean allowSpeech = earphones ? ttsOn : soundWithoutEarphones;
        if (allowSpeech && speech != null && !speech.isEmpty()) {
            speak(speech);
        }
        playTone();
        vibrate(repeatVibrate);
    }

    /** 설정 화면 테스트용 (진동은 한 번만). */
    public void playTest(String speech, boolean ttsOn, boolean soundWithoutEarphones) {
        play(speech, ttsOn, false, soundWithoutEarphones);
    }

    private void requestDuck() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            }
        } catch (Exception ignored) {
        }
    }

    private void abandonDuck() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Exception ignored) {
        }
    }

    private void speak(String text) {
        if (tts == null) return;
        if (!ttsReady) {
            pendingText = text;
            return;
        }
        speakNow(text);
    }

    private void speakNow(String text) {
        if (tts == null) return;
        requestDuck();
        try {
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(String utteranceId) {
                    abandonDuck();
                }

                @Override
                public void onError(String utteranceId) {
                    abandonDuck();
                }
            });
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "metro_" + System.currentTimeMillis());
        } catch (Exception e) {
            abandonDuck();
        }
    }

    private void playTone() {
        if (tone == null) return;
        try {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250);
        } catch (Exception ignored) {
        }
    }

    public void vibrate(boolean repeat) {
        if (vibrator == null) return;
        try {
            if (!vibrator.hasVibrator()) return;
            long[] pattern = new long[]{0, 500, 250, 500, 250, 700};
            if (Build.VERSION.SDK_INT >= 26) {
                if (repeat) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
                } else {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
                }
            } else {
                vibrator.vibrate(pattern, repeat ? 0 : -1);
            }
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        try {
            if (vibrator != null) vibrator.cancel();
        } catch (Exception ignored) {
        }
        try {
            if (tts != null) tts.stop();
        } catch (Exception ignored) {
        }
        abandonDuck();
    }

    public void release() {
        stop();
        try {
            if (tts != null) {
                tts.shutdown();
                tts = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (tone != null) {
                tone.release();
                tone = null;
            }
        } catch (Exception ignored) {
        }
    }
}
