/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.remotecontrol;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import androidx.annotation.RequiresApi;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.util.RemoteLogger;

import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class RCWebRTCManager {

    private static final String TAG = "RCWebRTCManager";
    private static final int VIDEO_FPS = 15;

    private final Context context;
    private final RemoteControlManager rcManager;
    private final Intent projectionResultData;
    private final List<String> stunUrls;
    private final String turnUrl;
    private final String turnUsername;
    private final String turnPassword;

    private EglBase eglBase;
    private PeerConnectionFactory peerConnectionFactory;
    private PeerConnection peerConnection;
    private VideoSource videoSource;
    private VideoTrack videoTrack;
    private VideoCapturer videoCapturer;
    private SurfaceTextureHelper surfaceTextureHelper;
    private DataChannel dataChannel;
    private Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean disposed = false;

    public RCWebRTCManager(Context context, RemoteControlManager rcManager,
                           Intent projectionResultData,
                           List<String> stunUrls, String turnUrl,
                           String turnUsername, String turnPassword) {
        this.context = context;
        this.rcManager = rcManager;
        this.projectionResultData = projectionResultData;
        this.stunUrls = stunUrls != null ? stunUrls : new ArrayList<>();
        this.turnUrl = turnUrl;
        this.turnUsername = turnUsername;
        this.turnPassword = turnPassword;
    }

    private static volatile boolean factoryInitialized = false;

    public void start() {
        eglBase = EglBase.create();

        if (!factoryInitialized) {
            PeerConnectionFactory.InitializationOptions initOptions =
                    PeerConnectionFactory.InitializationOptions.builder(context)
                            .setEnableInternalTracer(false)
                            .createInitializationOptions();
            PeerConnectionFactory.initialize(initOptions);
            factoryInitialized = true;
        }

        PeerConnectionFactory.Options options = new PeerConnectionFactory.Options();
        peerConnectionFactory = PeerConnectionFactory.builder()
                .setOptions(options)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                        eglBase.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(
                        eglBase.getEglBaseContext()))
                .createPeerConnectionFactory();

        videoSource = peerConnectionFactory.createVideoSource(true);
        videoTrack = peerConnectionFactory.createVideoTrack("screen_track", videoSource);
        videoTrack.setEnabled(true);

        surfaceTextureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.getEglBaseContext());

        MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                Log.d(TAG, "MediaProjection stopped");
                if (!disposed) {
                    mainHandler.post(() -> rcManager.stopSession());
                }
            }
        };

        videoCapturer = new ScreenCapturerAndroid(
                projectionResultData, projectionCallback);
        videoCapturer.initialize(surfaceTextureHelper, context, videoSource.getCapturerObserver());
        int[] screenSize = getScreenSize();
        videoCapturer.startCapture(screenSize[0], screenSize[1], VIDEO_FPS);

        createPeerConnection();
        createOffer();
    }

    private void createPeerConnection() {
        List<PeerConnection.IceServer> iceServers = new ArrayList<>();
        // One ICE server per STUN URL: libwebrtc gathers candidates from all of them in parallel
        for (String stunUrl : stunUrls) {
            if (stunUrl != null && !stunUrl.isEmpty()) {
                iceServers.add(PeerConnection.IceServer.builder(stunUrl).createIceServer());
            }
        }
        if (turnUrl != null && !turnUrl.isEmpty()) {
            iceServers.add(PeerConnection.IceServer.builder(turnUrl)
                    .setUsername(turnUsername != null ? turnUsername : "")
                    .setPassword(turnPassword != null ? turnPassword : "")
                    .createIceServer());
        }

        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(iceServers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;

        peerConnection = peerConnectionFactory.createPeerConnection(config, new PeerConnection.Observer() {
            @Override
            public void onSignalingChange(PeerConnection.SignalingState signalingState) {}

            @Override
            public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
                RemoteLogger.log(context, Const.LOG_INFO, "RC: ICE state " + state);
                if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                        state == PeerConnection.IceConnectionState.FAILED ||
                        state == PeerConnection.IceConnectionState.CLOSED) {
                    if (!disposed) {
                        mainHandler.post(() -> rcManager.stopSession());
                    }
                }
            }

            @Override
            public void onIceConnectionReceivingChange(boolean b) {}

            @Override
            public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}

            @Override
            public void onIceCandidate(IceCandidate iceCandidate) {
                try {
                    JSONObject candidateObj = new JSONObject();
                    candidateObj.put("sdpMLineIndex", iceCandidate.sdpMLineIndex);
                    candidateObj.put("sdpMid", iceCandidate.sdpMid);
                    candidateObj.put("candidate", iceCandidate.sdp);

                    JSONObject msg = new JSONObject();
                    msg.put("type", "iceCandidate");
                    msg.put("candidate", candidateObj);
                    rcManager.sendSignaling(msg);
                } catch (Exception e) {
                    Log.e(TAG, "Error sending ICE candidate", e);
                }
            }

            @Override
            public void onIceCandidatesRemoved(IceCandidate[] iceCandidates) {}

            @Override
            public void onAddStream(MediaStream mediaStream) {}

            @Override
            public void onRemoveStream(MediaStream mediaStream) {}

            @Override
            public void onDataChannel(DataChannel dc) {
                dataChannel = dc;
                dataChannel.registerObserver(new DataChannel.Observer() {
                    @Override
                    public void onBufferedAmountChange(long l) {}

                    @Override
                    public void onStateChange() {}

                    @Override
                    public void onMessage(DataChannel.Buffer buffer) {
                        handleDataChannelMessage(buffer);
                    }
                });
            }

            @Override
            public void onRenegotiationNeeded() {}

            @Override
            public void onAddTrack(org.webrtc.RtpReceiver rtpReceiver, MediaStream[] mediaStreams) {}
        });

        peerConnection.addTrack(videoTrack);

        DataChannel.Init dcInit = new DataChannel.Init();
        dcInit.ordered = true;
        dataChannel = peerConnection.createDataChannel("input", dcInit);
        dataChannel.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long l) {}

            @Override
            public void onStateChange() {}

            @Override
            public void onMessage(DataChannel.Buffer buffer) {
                handleDataChannelMessage(buffer);
            }
        });
    }

    private void createOffer() {
        MediaConstraints constraints = new MediaConstraints();
        peerConnection.createOffer(new SdpObserver() {
            @Override
            public void onCreateSuccess(SessionDescription sdp) {
                peerConnection.setLocalDescription(new SimpleSdpObserver(), sdp);
                try {
                    JSONObject msg = new JSONObject();
                    msg.put("type", "sdpOffer");
                    msg.put("sdp", sdp.description);
                    rcManager.sendSignaling(msg);
                } catch (Exception e) {
                    Log.e(TAG, "Error sending SDP offer", e);
                }
            }

            @Override
            public void onSetSuccess() {}

            @Override
            public void onCreateFailure(String s) {
                Log.e(TAG, "Create offer failure: " + s);
            }

            @Override
            public void onSetFailure(String s) {}
        }, constraints);
    }

    public void handleSignalingMessage(JSONObject message) {
        if (disposed || peerConnection == null) return;
        try {
            String type = message.getString("type");
            if ("sdpAnswer".equals(type)) {
                String sdp = message.getString("sdp");
                SessionDescription answer = new SessionDescription(SessionDescription.Type.ANSWER, sdp);
                peerConnection.setRemoteDescription(new SimpleSdpObserver(), answer);
                RemoteLogger.log(context, Const.LOG_INFO, "RC: remote description set");
            } else if ("iceCandidate".equals(type)) {
                JSONObject candidateObj = message.getJSONObject("candidate");
                IceCandidate candidate = new IceCandidate(
                        candidateObj.getString("sdpMid"),
                        candidateObj.getInt("sdpMLineIndex"),
                        candidateObj.getString("candidate"));
                peerConnection.addIceCandidate(candidate);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error handling signaling message", e);
        }
    }

    private void handleDataChannelMessage(DataChannel.Buffer buffer) {
        ByteBuffer data = buffer.data;
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        String json = new String(bytes, StandardCharsets.UTF_8);
        try {
            JSONObject input = new JSONObject(json);
            RCInputInjector.inject(context, input);
        } catch (Exception e) {
            Log.e(TAG, "Error processing input", e);
        }
    }

    private int[] getScreenSize() {
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        int width, height;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            width = bounds.width();
            height = bounds.height();
        } else {
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            width = dm.widthPixels;
            height = dm.heightPixels;
        }
        Log.d(TAG, "Screen size for capture: " + width + "x" + height);
        return new int[]{width, height};
    }

    public void dispose() {
        disposed = true;
        try {
            if (videoCapturer != null) {
                videoCapturer.stopCapture();
                videoCapturer.dispose();
                videoCapturer = null;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error stopping capturer", e);
        }

        if (surfaceTextureHelper != null) {
            surfaceTextureHelper.dispose();
            surfaceTextureHelper = null;
        }

        if (videoTrack != null) {
            videoTrack.dispose();
            videoTrack = null;
        }

        if (videoSource != null) {
            videoSource.dispose();
            videoSource = null;
        }

        if (dataChannel != null) {
            dataChannel.close();
            dataChannel = null;
        }

        if (peerConnection != null) {
            peerConnection.close();
            peerConnection.dispose();
            peerConnection = null;
        }

        if (peerConnectionFactory != null) {
            peerConnectionFactory.dispose();
            peerConnectionFactory = null;
        }

        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }
    }

    private static class SimpleSdpObserver implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription sessionDescription) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String s) {}
        @Override public void onSetFailure(String s) {}
    }
}
