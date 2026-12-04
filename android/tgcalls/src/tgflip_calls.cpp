// Dpadgram's glue between the app (CallEngine.kt, dev builds) and Telegram's tgcalls (docs/calls-plan.md).
// One call at a time: start() makes a tgcalls Instance from what TDLib's CallStateReady says, signalling
// goes both ways through TDLib (onSignaling -> sendCallSignalingData, UpdateNewCallSignalingData ->
// receiveSignaling), stop() ends it and release() frees it. The sound goes through WebRTC's Java audio
// device module (made on the Java side), wrapped so calls it doesn't support don't crash.
// Written for Dpadgram (MIT); tgcalls is LGPL-3.0, WebRTC BSD.

#include <jni.h>
#include <android/log.h>

#include <array>
#include <atomic>
#include <cstdarg>
#include <cstring>
#include <optional>
#include <memory>
#include <set>
#include <string>
#include <vector>

#include "tgcalls/Instance.h"
#include "tgcalls/v2/InstanceV2Impl.h"
#include "tgcalls/v2/InstanceV2ReferenceImpl.h"
#include "api/audio/audio_device.h"
#include "api/environment/environment.h"
#include "api/environment/environment_factory.h"
#include "api/make_ref_counted.h"
#include "api/scoped_refptr.h"
#include "sdk/android/native_api/base/init.h"
#include "sdk/android/native_api/jni/jvm.h"

#define LOG_TAG "TGFlipCalls"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

// The engines today's official apps speak (Telegram Android and Desktop register these two)
const auto kRegisteredV2 = tgcalls::Register<tgcalls::InstanceV2Impl>();
const auto kRegisteredV2Reference = tgcalls::Register<tgcalls::InstanceV2ReferenceImpl>();

// WebRTC's Android audio module stops the program (RTC_CHECK_NOTREACHED) on calls a phone has no use
// for, and tgcalls makes some of them (choosing the default device, asking for names). These are
// answered here; everything else goes to the real module.
class SafeAudioDevice : public webrtc::AudioDeviceModule {
public:
    explicit SafeAudioDevice(webrtc::scoped_refptr<webrtc::AudioDeviceModule> inner) : _inner(std::move(inner)) {}

    int32_t ActiveAudioLayer(AudioLayer *layer) const override { return _inner->ActiveAudioLayer(layer); }
    int32_t RegisterAudioCallback(webrtc::AudioTransport *callback) override { return _inner->RegisterAudioCallback(callback); }
    int32_t Init() override { return _inner->Init(); }
    int32_t Terminate() override { return _inner->Terminate(); }
    bool Initialized() const override { return _inner->Initialized(); }
    int16_t PlayoutDevices() override { return 1; }
    int16_t RecordingDevices() override { return 1; }
    int32_t PlayoutDeviceName(uint16_t index, char name[webrtc::kAdmMaxDeviceNameSize], char guid[webrtc::kAdmMaxGuidSize]) override {
        return deviceName(index, name, guid);
    }
    int32_t RecordingDeviceName(uint16_t index, char name[webrtc::kAdmMaxDeviceNameSize], char guid[webrtc::kAdmMaxGuidSize]) override {
        return deviceName(index, name, guid);
    }
    int32_t SetPlayoutDevice(uint16_t) override { return 0; }
    int32_t SetPlayoutDevice(WindowsDeviceType) override { return 0; }
    int32_t SetRecordingDevice(uint16_t) override { return 0; }
    int32_t SetRecordingDevice(WindowsDeviceType) override { return 0; }
    int32_t PlayoutIsAvailable(bool *available) override { return _inner->PlayoutIsAvailable(available); }
    int32_t InitPlayout() override { return _inner->InitPlayout(); }
    bool PlayoutIsInitialized() const override { return _inner->PlayoutIsInitialized(); }
    int32_t RecordingIsAvailable(bool *available) override { return _inner->RecordingIsAvailable(available); }
    int32_t InitRecording() override { return _inner->InitRecording(); }
    bool RecordingIsInitialized() const override { return _inner->RecordingIsInitialized(); }
    int32_t StartPlayout() override { return _inner->StartPlayout(); }
    int32_t StopPlayout() override { return _inner->StopPlayout(); }
    bool Playing() const override { return _inner->Playing(); }
    int32_t StartRecording() override { return _inner->StartRecording(); }
    int32_t StopRecording() override { return _inner->StopRecording(); }
    bool Recording() const override { return _inner->Recording(); }
    int32_t InitSpeaker() override { return _inner->InitSpeaker(); }
    bool SpeakerIsInitialized() const override { return _inner->SpeakerIsInitialized(); }
    int32_t InitMicrophone() override { return _inner->InitMicrophone(); }
    bool MicrophoneIsInitialized() const override { return _inner->MicrophoneIsInitialized(); }
    int32_t SpeakerVolumeIsAvailable(bool *available) override { return _inner->SpeakerVolumeIsAvailable(available); }
    int32_t SetSpeakerVolume(uint32_t volume) override { return _inner->SetSpeakerVolume(volume); }
    int32_t SpeakerVolume(uint32_t *volume) const override { return _inner->SpeakerVolume(volume); }
    int32_t MaxSpeakerVolume(uint32_t *volume) const override { return _inner->MaxSpeakerVolume(volume); }
    int32_t MinSpeakerVolume(uint32_t *volume) const override { return _inner->MinSpeakerVolume(volume); }
    int32_t MicrophoneVolumeIsAvailable(bool *available) override { *available = false; return 0; }
    int32_t SetMicrophoneVolume(uint32_t) override { return -1; }
    int32_t MicrophoneVolume(uint32_t *) const override { return -1; }
    int32_t MaxMicrophoneVolume(uint32_t *) const override { return -1; }
    int32_t MinMicrophoneVolume(uint32_t *) const override { return -1; }
    int32_t SpeakerMuteIsAvailable(bool *available) override { *available = false; return 0; }
    int32_t SetSpeakerMute(bool) override { return -1; }
    int32_t SpeakerMute(bool *) const override { return -1; }
    int32_t MicrophoneMuteIsAvailable(bool *available) override { *available = false; return 0; }
    int32_t SetMicrophoneMute(bool) override { return -1; }
    int32_t MicrophoneMute(bool *) const override { return -1; }
    int32_t StereoPlayoutIsAvailable(bool *available) const override { return _inner->StereoPlayoutIsAvailable(available); }
    int32_t SetStereoPlayout(bool enable) override { return _inner->SetStereoPlayout(enable); }
    int32_t StereoPlayout(bool *enabled) const override { return _inner->StereoPlayout(enabled); }
    int32_t StereoRecordingIsAvailable(bool *available) const override { return _inner->StereoRecordingIsAvailable(available); }
    int32_t SetStereoRecording(bool enable) override { return _inner->SetStereoRecording(enable); }
    int32_t StereoRecording(bool *enabled) const override { return _inner->StereoRecording(enabled); }
    int32_t PlayoutDelay(uint16_t *delay) const override { return _inner->PlayoutDelay(delay); }
    bool BuiltInAECIsAvailable() const override { return _inner->BuiltInAECIsAvailable(); }
    bool BuiltInAGCIsAvailable() const override { return false; }
    bool BuiltInNSIsAvailable() const override { return _inner->BuiltInNSIsAvailable(); }
    int32_t EnableBuiltInAEC(bool enable) override { return _inner->EnableBuiltInAEC(enable); }
    int32_t EnableBuiltInAGC(bool) override { return -1; }
    int32_t EnableBuiltInNS(bool enable) override { return _inner->EnableBuiltInNS(enable); }
    int32_t GetPlayoutUnderrunCount() const override { return _inner->GetPlayoutUnderrunCount(); }
    std::optional<Stats> GetStats() const override { return _inner->GetStats(); }

private:
    static int32_t deviceName(uint16_t index, char *name, char *guid) {
        if (index != 0) return -1;
        snprintf(name, webrtc::kAdmMaxDeviceNameSize, "default");
        snprintf(guid, webrtc::kAdmMaxGuidSize, "default");
        return 0;
    }

    webrtc::scoped_refptr<webrtc::AudioDeviceModule> _inner;
};

// The Java CallEngine of a call, reached from tgcalls' threads; `alive` goes false once the app let go
struct JavaSide {
    jobject engine = nullptr;
    std::atomic<bool> alive{true};
};

struct Call {
    std::shared_ptr<JavaSide> java;
    std::unique_ptr<tgcalls::Instance> instance;
};

void callJava(const std::shared_ptr<JavaSide> &java, const char *method, const char *signature, ...) {
    if (!java->alive) return;
    JNIEnv *env = webrtc::AttachCurrentThreadIfNeeded();
    jclass cls = env->GetObjectClass(java->engine);
    jmethodID id = env->GetMethodID(cls, method, signature);
    env->DeleteLocalRef(cls);
    if (!id) { env->ExceptionClear(); LOGI("CallEngine has no %s%s", method, signature); return; }
    va_list args;
    va_start(args, signature);
    env->CallVoidMethodV(java->engine, id, args);
    va_end(args);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

std::string str(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *chars = env->GetStringUTFChars(s, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(s, chars);
    return result;
}

std::string strAt(JNIEnv *env, jobjectArray array, int i) {
    auto s = (jstring) env->GetObjectArrayElement(array, i);
    std::string result = str(env, s);
    if (s) env->DeleteLocalRef(s);
    return result;
}

std::vector<uint8_t> bytes(JNIEnv *env, jbyteArray array) {
    if (!array) return {};
    jsize size = env->GetArrayLength(array);
    std::vector<uint8_t> result(size);
    env->GetByteArrayRegion(array, 0, size, (jbyte *) result.data());
    return result;
}

std::string hex(const std::vector<uint8_t> &data) {
    static const char *digits = "0123456789abcdef";
    std::string result;
    for (uint8_t b : data) { result += digits[b >> 4]; result += digits[b & 15]; }
    return result;
}

Call *callOf(jlong handle) { return reinterpret_cast<Call *>(handle); }

} // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *jvm, void *) {
    webrtc::InitAndroid(jvm);
    return JNI_VERSION_1_6;
}

JNIEXPORT jobjectArray JNICALL Java_com_q43b_tgflip_CallEngine_nativeVersions(JNIEnv *env, jclass) {
    auto versions = tgcalls::Meta::Versions();
    jobjectArray result = env->NewObjectArray((jsize) versions.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < versions.size(); i++) {
        env->SetObjectArrayElement(result, (jsize) i, env->NewStringUTF(versions[i].c_str()));
    }
    return result;
}

JNIEXPORT jint JNICALL Java_com_q43b_tgflip_CallEngine_nativeMaxLayer(JNIEnv *, jclass) {
    return tgcalls::Meta::MaxLayer();
}

// The servers come as parallel arrays, one entry per TDLib callServer: reflector = Telegram's relay
// (with its peer tag), else a WebRTC STUN/TURN server. Mapped as Telegram Desktop maps them.
JNIEXPORT jlong JNICALL Java_com_q43b_tgflip_CallEngine_nativeStart(
        JNIEnv *env, jobject thiz, jstring version, jbyteArray key, jboolean outgoing, jboolean allowP2p,
        jint maxLayer, jstring customParameters, jlongArray ids, jobjectArray ipv4, jobjectArray ipv6,
        jintArray ports, jbooleanArray reflector, jobjectArray tags, jbooleanArray tcp, jobjectArray users,
        jobjectArray passwords, jbooleanArray turn, jbooleanArray stun, jobject audioDevice, jstring logPath) {
    auto keyBytes = bytes(env, key);
    if (keyBytes.size() != tgcalls::EncryptionKey::kSize) {
        LOGI("Wrong key size %d", (int) keyBytes.size());
        return 0;
    }
    auto keyValue = std::make_shared<std::array<uint8_t, tgcalls::EncryptionKey::kSize>>();
    memcpy(keyValue->data(), keyBytes.data(), keyBytes.size());

    auto java = std::make_shared<JavaSide>();
    java->engine = env->NewGlobalRef(thiz);

    // WebRTC's JavaAudioDeviceModule makes its native side from an Environment (M159: getNative(envRef));
    // the Java object keeps that native module until its release(), the environment lives with the call
    auto webrtcEnv = std::make_shared<webrtc::Environment>(webrtc::CreateEnvironment());
    jclass deviceClass = env->GetObjectClass(audioDevice);
    jmethodID getNative = env->GetMethodID(deviceClass, "getNative", "(J)J");
    env->DeleteLocalRef(deviceClass);
    jlong devicePointer = getNative ? env->CallLongMethod(audioDevice, getNative, (jlong) webrtcEnv.get()) : 0;
    if (env->ExceptionCheck()) { env->ExceptionClear(); devicePointer = 0; }
    if (!devicePointer) {
        LOGI("No audio device");
        env->DeleteGlobalRef(java->engine);
        return 0;
    }
    webrtc::scoped_refptr<webrtc::AudioDeviceModule> inner(reinterpret_cast<webrtc::AudioDeviceModule *>(devicePointer));

    tgcalls::Descriptor descriptor = {
        .version = str(env, version),
        .config = tgcalls::Config{
            .initializationTimeout = 30.,
            .receiveTimeout = 20.,
            .dataSaving = tgcalls::DataSaving::Never,
            .enableP2P = (bool) allowP2p,
            .enableAEC = true,
            .enableNS = true,
            .enableAGC = true,
            .enableVolumeControl = true,
            .maxApiLayer = maxLayer,
            .customParameters = str(env, customParameters),
        },
        .encryptionKey = tgcalls::EncryptionKey(std::move(keyValue), (bool) outgoing),
        .stateUpdated = [java](tgcalls::State state) {
            callJava(java, "onState", "(I)V", (jint) state);
        },
        .signalBarsUpdated = [java](int bars) {
            callJava(java, "onSignalBars", "(I)V", (jint) bars);
        },
        .signalingDataEmitted = [java](const std::vector<uint8_t> &data) {
            if (!java->alive) return;
            JNIEnv *e = webrtc::AttachCurrentThreadIfNeeded();
            jbyteArray array = e->NewByteArray((jsize) data.size());
            e->SetByteArrayRegion(array, 0, (jsize) data.size(), (const jbyte *) data.data());
            callJava(java, "onSignaling", "([B)V", array);
            e->DeleteLocalRef(array);
        },
        .createAudioDeviceModule = [inner, webrtcEnv](webrtc::TaskQueueFactory *) {
            return webrtc::scoped_refptr<webrtc::AudioDeviceModule>(webrtc::make_ref_counted<SafeAudioDevice>(inner));
        },
    };
    descriptor.config.logPath.data = str(env, logPath);

    jsize count = env->GetArrayLength(ids);
    std::vector<jlong> idList(count);
    env->GetLongArrayRegion(ids, 0, count, idList.data());
    std::vector<jint> portList(count);
    env->GetIntArrayRegion(ports, 0, count, portList.data());
    std::vector<jboolean> isReflector(count), isTcp(count), isTurn(count), isStun(count);
    env->GetBooleanArrayRegion(reflector, 0, count, isReflector.data());
    env->GetBooleanArrayRegion(tcp, 0, count, isTcp.data());
    env->GetBooleanArrayRegion(turn, 0, count, isTurn.data());
    env->GetBooleanArrayRegion(stun, 0, count, isStun.data());

    // Reflectors are numbered 1, 2, ... in the order of their ids (as Desktop does)
    std::set<jlong> reflectorIds;
    for (jsize i = 0; i < count; i++) if (isReflector[i]) reflectorIds.insert(idList[i]);

    for (jsize i = 0; i < count; i++) {
        std::string host4 = strAt(env, ipv4, i), host6 = strAt(env, ipv6, i);
        auto port = (uint16_t) portList[i];
        if (isReflector[i]) {
            auto tagArray = (jbyteArray) env->GetObjectArrayElement(tags, i);
            auto tag = bytes(env, tagArray);
            if (tagArray) env->DeleteLocalRef(tagArray);
            if (tag.size() == 16 && !isTcp[i]) {
                tgcalls::Endpoint endpoint;
                endpoint.endpointId = idList[i];
                endpoint.host = tgcalls::EndpointHost{host4, host6};
                endpoint.port = port;
                endpoint.type = tgcalls::EndpointType::UdpRelay;
                memcpy(endpoint.peerTag, tag.data(), 16);
                descriptor.endpoints.push_back(endpoint);
            }
            auto id = (uint8_t) (std::distance(reflectorIds.begin(), reflectorIds.find(idList[i])) + 1);
            for (const auto &host : {host4, host6}) {
                if (host.empty()) continue;
                descriptor.rtcServers.push_back(tgcalls::RtcServer{
                    .id = id, .host = host, .port = port, .login = "reflector", .password = hex(tag),
                    .isTurn = true, .isTcp = (bool) isTcp[i]});
            }
        } else {
            std::string user = strAt(env, users, i), password = strAt(env, passwords, i);
            for (const auto &host : {host4, host6}) {
                if (host.empty()) continue;
                if (isStun[i]) {
                    descriptor.rtcServers.push_back(tgcalls::RtcServer{.host = host, .port = port, .isTurn = false});
                }
                if (isTurn[i] && !user.empty() && !password.empty()) {
                    descriptor.rtcServers.push_back(tgcalls::RtcServer{
                        .host = host, .port = port, .login = user, .password = password, .isTurn = true});
                }
            }
        }
    }

    LOGI("Starting a call: version %s, %d endpoints, %d servers, p2p %d", descriptor.version.c_str(),
         (int) descriptor.endpoints.size(), (int) descriptor.rtcServers.size(), (int) allowP2p);
    auto instance = tgcalls::Meta::Create(descriptor.version, std::move(descriptor));
    if (!instance) {
        java->alive = false;
        env->DeleteGlobalRef(java->engine);
        return 0;
    }
    auto call = new Call{java, std::move(instance)};
    return reinterpret_cast<jlong>(call);
}

JNIEXPORT void JNICALL Java_com_q43b_tgflip_CallEngine_nativeReceiveSignaling(JNIEnv *env, jobject, jlong handle, jbyteArray data) {
    if (auto call = callOf(handle); call && call->instance) call->instance->receiveSignalingData(bytes(env, data));
}

JNIEXPORT void JNICALL Java_com_q43b_tgflip_CallEngine_nativeSetMute(JNIEnv *, jobject, jlong handle, jboolean mute) {
    if (auto call = callOf(handle); call && call->instance) call->instance->setMuteMicrophone(mute);
}

JNIEXPORT void JNICALL Java_com_q43b_tgflip_CallEngine_nativeSetNetworkType(JNIEnv *, jobject, jlong handle, jint type) {
    if (auto call = callOf(handle); call && call->instance) call->instance->setNetworkType((tgcalls::NetworkType) type);
}

// Ends the call; onStopped(debugLog) follows on another thread, after which release() may free it
JNIEXPORT void JNICALL Java_com_q43b_tgflip_CallEngine_nativeStop(JNIEnv *, jobject, jlong handle) {
    auto call = callOf(handle);
    if (!call || !call->instance) return;
    auto java = call->java;
    call->instance->stop([java](tgcalls::FinalState state) {
        if (!java->alive) return;
        JNIEnv *e = webrtc::AttachCurrentThreadIfNeeded();
        jstring log = e->NewStringUTF(state.debugLog.c_str());
        callJava(java, "onStopped", "(Ljava/lang/String;)V", log);
        e->DeleteLocalRef(log);
    });
}

JNIEXPORT void JNICALL Java_com_q43b_tgflip_CallEngine_nativeRelease(JNIEnv *env, jobject, jlong handle) {
    auto call = callOf(handle);
    if (!call) return;
    call->java->alive = false;
    call->instance.reset();
    env->DeleteGlobalRef(call->java->engine);
    delete call;
}

} // extern "C"
