package org.telegram.messenger.voip;

import org.webrtc.EglBase;

/**
 * Dpadgram's own stand-in, not Telegram's code: tgcalls' Android part (AndroidInterface.cpp) looks this
 * class up by this exact name to get a shared OpenGL context for its video encoders and decoders, even
 * in a voice call. Dpadgram has voice calls only, so there is no such context: WebRTC's video factories
 * accept null (they then work without OpenGL). Camera capture (the class's other methods in Telegram)
 * is never started here. See docs/calls-plan.md.
 */
public final class VideoCapturerDevice {
    private VideoCapturerDevice() {}

    public static EglBase.Context getSharedEGLContext() {
        return null;
    }
}
