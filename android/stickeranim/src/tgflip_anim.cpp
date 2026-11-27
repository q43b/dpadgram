// Direct mode's animated stickers: Telegram's animated (Lottie, TGS) and video (WebM) stickers turned
// into animated WebP on the phone, as the server's Animated stickers module does on the PC
// (modules/animated/__init__.py; this follows it step by step, with the same numbers apart from a
// faster WebP setting), so the app plays the result exactly as it plays the server's.
// - Lottie: gunzipped and drawn frame by frame with rlottie.
// - Video: the WebM is read here (a small reader for what stickers use) and both VP9 streams are
//   decoded with libvpx: the picture, and the transparency, which WebM keeps as a second VP9 stream
//   beside each frame (BlockAdditional, id 1). Android's own decoders would drop it.
// - libwebp writes the WebP; heavy stickers are slimmed like the module does (repeated frames merged,
//   then lower frame rates until it fits its size budget).
// Java: com.q43b.tgflip.StickerAnimator.animate(data, kind, size): kind 1 = Lottie, 2 = video;
// the WebP's bytes, or null (logged as StickerAnimator) when it couldn't be made.
#include <jni.h>
#include <android/log.h>
#include <zlib.h>
#include <rlottie.h>
#include <webp/encode.h>
#include <webp/mux.h>
#include <vpx/vpx_decoder.h>
#include <vpx/vp8dx.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <condition_variable>
#include <deque>
#include <vector>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "StickerAnimator", __VA_ARGS__)

namespace {

const int FPS = 20;
const int SLOWER_FPS[] = {15, 12, 10};  // tried in turn while a WebP is over its budget
const int MAX_SECONDS = 4;
const float QUALITY = 70;
#ifndef TGFLIP_METHOD
#define TGFLIP_METHOD 2  // the server's 4 takes twice as long on the phone, for files only ~6% smaller
#endif
const int METHOD = TGFLIP_METHOD;
const double BUDGET_144 = 150 * 1024;  // bytes for a 144 px sticker; scaled by the area for other sizes
const double SAME_FRAME = 1.0;  // average difference per channel (of 255) below which frames count as the same

// At most two conversions at once (the phone has 4 cores, a video sticker uses about two), so a
// sticker on screen needn't wait for one being got ready in the background
std::mutex slots_lock;
std::condition_variable slots_free;
int slots = 2;

struct Slot {
    Slot() {
        std::unique_lock<std::mutex> l(slots_lock);
        slots_free.wait(l, [] { return slots > 0; });
        slots--;
    }
    ~Slot() {
        std::lock_guard<std::mutex> l(slots_lock);
        slots++;
        slots_free.notify_one();
    }
};

struct Frames {
    int width = 0, height = 0;
    std::vector<std::vector<uint32_t>> pictures;  // ARGB (0xAARRGGBB), not premultiplied
    std::vector<double> times;  // start of each, ms
    double end = 0;  // ms
};

void fit(int width, int height, int size, int &w, int &h) {
    double scale = double(size) / std::max(width, height);
    w = std::max(1, int(std::lround(width * scale)));
    h = std::max(1, int(std::lround(height * scale)));
}

// ---- Lottie ----

std::string gunzip(const uint8_t *data, size_t size) {
    z_stream z{};
    if (inflateInit2(&z, 16 + MAX_WBITS) != Z_OK) throw std::runtime_error("zlib");
    z.next_in = const_cast<Bytef *>(data);
    z.avail_in = uInt(size);
    std::string out;
    char buffer[65536];
    int result;
    do {
        z.next_out = reinterpret_cast<Bytef *>(buffer);
        z.avail_out = sizeof buffer;
        result = inflate(&z, Z_NO_FLUSH);
        if (result != Z_OK && result != Z_STREAM_END) {
            inflateEnd(&z);
            throw std::runtime_error("not a gzipped Lottie");
        }
        out.append(buffer, sizeof buffer - z.avail_out);
        if (out.size() > 32 * 1024 * 1024) throw std::runtime_error("Lottie too big");
    } while (result != Z_STREAM_END);
    inflateEnd(&z);
    return out;
}

void unpremultiply(std::vector<uint32_t> &argb) {
    for (auto &p : argb) {
        uint32_t a = p >> 24;
        if (a == 255) continue;
        if (a == 0) { p = 0; continue; }
        uint32_t r = std::min(255u, ((p >> 16) & 255) * 255 / a);
        uint32_t g = std::min(255u, ((p >> 8) & 255) * 255 / a);
        uint32_t b = std::min(255u, (p & 255) * 255 / a);
        p = (a << 24) | (r << 16) | (g << 8) | b;
    }
}

Frames lottie_frames(const uint8_t *data, size_t size, int px) {
    auto animation = rlottie::Animation::loadFromData(gunzip(data, size), "tgs", "", false);
    if (!animation) throw std::runtime_error("rlottie couldn't read it");
    size_t total = animation->totalFrame();
    double rate = animation->frameRate();
    if (rate <= 0) rate = 60;
    size_t aw = 0, ah = 0;
    animation->size(aw, ah);
    Frames f;
    fit(int(aw ? aw : px), int(ah ? ah : px), px, f.width, f.height);
    int step = std::max(1, int(std::lround(rate / FPS)));  // 60 fps stickers: every 3rd frame
    size_t last = std::min(total, size_t(rate * MAX_SECONDS));
    size_t i = 0;
    for (; i < last; i += step) {
        std::vector<uint32_t> picture(size_t(f.width) * f.height);
        rlottie::Surface surface(picture.data(), f.width, f.height, size_t(f.width) * 4);
        animation->renderSync(i, surface);
        unpremultiply(picture);
        f.pictures.push_back(std::move(picture));
        f.times.push_back(1000.0 * i / rate);
    }
    f.end = f.pictures.empty() ? 0 : 1000.0 * i / rate;  // the last frame's number + step
    return f;
}

// ---- WebM (Matroska): only what stickers use ----

struct Block {
    double ms;
    const uint8_t *frame;
    size_t frame_size;
    const uint8_t *alpha = nullptr;
    size_t alpha_size = 0;
};

struct WebM {
    std::vector<Block> blocks;
    int width = 0, height = 0;
};

// An element's id keeps its length marker; its size doesn't. All ones = unknown size.
bool read_id(const uint8_t *p, size_t n, size_t &pos, uint32_t &id) {
    if (pos >= n) return false;
    int length = __builtin_clz(uint32_t(p[pos]) << 24 | 0x800000) + 1;
    if (length > 4 || pos + length > n) return false;
    id = 0;
    for (int i = 0; i < length; i++) id = id << 8 | p[pos + i];
    pos += length;
    return true;
}

bool read_size(const uint8_t *p, size_t n, size_t &pos, uint64_t &size, bool &unknown) {
    if (pos >= n || p[pos] == 0) return false;
    int length = __builtin_clz(uint32_t(p[pos]) << 24) + 1;
    if (pos + length > n) return false;
    uint64_t value = p[pos] & (0xFF >> length);
    bool ones = value == uint64_t(0xFF >> length);
    for (int i = 1; i < length; i++) {
        value = value << 8 | p[pos + i];
        ones = ones && p[pos + i] == 0xFF;
    }
    pos += length;
    size = value;
    unknown = ones;
    return true;
}

uint64_t read_uint(const uint8_t *p, uint64_t size) {
    uint64_t v = 0;
    for (uint64_t i = 0; i < size && i < 8; i++) v = v << 8 | p[i];
    return v;
}

WebM read_webm(const uint8_t *p, size_t n) {
    WebM webm;
    uint64_t scale = 1000000;  // TimecodeScale, ns per tick
    uint64_t cluster = 0;
    uint64_t add_id = 1;
    bool pending = false, in_group = false;
    Block block{};
    size_t group_end = 0;
    auto flush = [&] {
        if (pending) webm.blocks.push_back(block);
        pending = false;
    };
    // A Block or SimpleBlock: track number, time from the cluster's (int16), flags, then the frame
    auto parse_block = [&](const uint8_t *d, uint64_t size) {
        size_t pos = 0;
        uint64_t track;
        bool unknown;
        if (!read_size(d, size, pos, track, unknown) || pos + 3 > size) return;
        int16_t relative = int16_t(d[pos] << 8 | d[pos + 1]);
        uint8_t flags = d[pos + 2];
        pos += 3;
        if (flags & 0x06) return;  // laced: stickers never are
        block = Block{double((int64_t(cluster) + relative) * scale) / 1e6, d + pos, size_t(size - pos)};
        pending = true;
    };
    size_t pos = 0;
    while (pos < n) {
        if (in_group && pos >= group_end) {
            flush();
            in_group = false;
        }
        uint32_t id;
        uint64_t size;
        bool unknown;
        if (!read_id(p, n, pos, id) || !read_size(p, n, pos, size, unknown)) break;
        switch (id) {
            // Containers: read on into them (their children follow), whatever their size
            case 0x18538067: case 0x1654AE6B: case 0xAE: case 0xE0: case 0x1549A966:  // Segment, Tracks, TrackEntry, Video, Info
            case 0x75A1:  // BlockAdditions
                continue;
            case 0xA6:  // BlockMore
                add_id = 1;
                continue;
            case 0x1F43B675:  // Cluster
                flush();
                in_group = false;
                continue;
            case 0xA0:  // BlockGroup
                flush();
                in_group = true;
                group_end = unknown ? n : pos + size;
                continue;
            default:
                break;
        }
        if (unknown || pos + size > n) break;
        const uint8_t *d = p + pos;
        pos += size;
        switch (id) {
            case 0x2AD7B1: scale = read_uint(d, size); break;  // TimecodeScale
            case 0xE7: cluster = read_uint(d, size); break;  // Timecode (the cluster's)
            case 0xB0: webm.width = int(read_uint(d, size)); break;  // PixelWidth
            case 0xBA: webm.height = int(read_uint(d, size)); break;  // PixelHeight
            case 0xA3: flush(); parse_block(d, size); flush(); break;  // SimpleBlock
            case 0xA1: parse_block(d, size); break;  // Block (in a BlockGroup)
            case 0xEE: add_id = read_uint(d, size); break;  // BlockAddID
            case 0xA5:  // BlockAdditional: id 1 is the transparency
                if (pending && add_id == 1) {
                    block.alpha = d;
                    block.alpha_size = size_t(size);
                }
                break;
            default: break;
        }
    }
    flush();
    return webm;
}

// ---- VP9 ----

struct Decoder {
    vpx_codec_ctx_t ctx{};
    bool ready = false;
    Decoder() {
        vpx_codec_dec_cfg_t cfg{};
        cfg.threads = 1;
        ready = vpx_codec_dec_init(&ctx, vpx_codec_vp9_dx(), &cfg, 0) == VPX_CODEC_OK;
        if (!ready) throw std::runtime_error("libvpx couldn't start");
    }
    ~Decoder() { if (ready) vpx_codec_destroy(&ctx); }
    // The picture this frame shows (VP9 in WebM: one per block), or null
    vpx_image_t *decode(const uint8_t *data, size_t size) {
        if (vpx_codec_decode(&ctx, data, unsigned(size), nullptr, 0) != VPX_CODEC_OK) return nullptr;
        vpx_codec_iter_t iter = nullptr;
        vpx_image_t *last = nullptr;
        while (vpx_image_t *image = vpx_codec_get_frame(&ctx, &iter)) last = image;
        return last;
    }
};

inline uint8_t clamp(int v) { return uint8_t(v < 0 ? 0 : v > 255 ? 255 : v); }

// A transparency picture: the Y plane of the alpha stream's frame
struct Alpha {
    std::vector<uint8_t> plane;
    int width = 0, height = 0;
};

// YUV (any 8-bit layout) to RGBA bytes, the transparency from the alpha picture
std::vector<uint8_t> to_rgba(const vpx_image_t *image, const Alpha *alpha) {
    int w = int(image->d_w), h = int(image->d_h);
    if (image->fmt & VPX_IMG_FMT_HIGHBITDEPTH) throw std::runtime_error("high bit depth video");
    bool full = image->range == VPX_CR_FULL_RANGE;
    bool bt709 = image->cs == VPX_CS_BT_709;
    // Fixed point (×1024) BT.601 or BT.709
    int ky = full ? 1024 : 1192;
    int rv = bt709 ? (full ? 1613 : 1836) : (full ? 1436 : 1634);
    int gu = bt709 ? (full ? 192 : 218) : (full ? 352 : 401);
    int gv = bt709 ? (full ? 479 : 546) : (full ? 731 : 832);
    int bu = bt709 ? (full ? 1900 : 2163) : (full ? 1815 : 2066);
    int y0 = full ? 0 : 16;
    bool has_alpha = alpha && alpha->width == w && alpha->height == h;
    std::vector<uint8_t> out(size_t(w) * h * 4);
    for (int y = 0; y < h; y++) {
        const uint8_t *py = image->planes[0] + y * image->stride[0];
        const uint8_t *pu = image->planes[1] + (y >> image->y_chroma_shift) * image->stride[1];
        const uint8_t *pv = image->planes[2] + (y >> image->y_chroma_shift) * image->stride[2];
        const uint8_t *pa = has_alpha ? alpha->plane.data() + size_t(y) * w : nullptr;
        uint8_t *o = out.data() + size_t(y) * w * 4;
        for (int x = 0; x < w; x++) {
            int c = (py[x] - y0) * ky;
            int u = pu[x >> image->x_chroma_shift] - 128;
            int v = pv[x >> image->x_chroma_shift] - 128;
            o[0] = clamp((c + rv * v + 512) >> 10);
            o[1] = clamp((c - gu * u - gv * v + 512) >> 10);
            o[2] = clamp((c + bu * u + 512) >> 10);
            o[3] = pa ? pa[x] : 255;
            o += 4;
        }
    }
    return out;
}

// RGBA bytes scaled to w × h, as ARGB: each pixel the average of the source pixels it covers,
// weighted by their transparency (so see-through pixels don't darken the edges). libwebp's own
// rescaler did the same but took most of a video sticker's time on the phone (1.6 of 2 s).
std::vector<uint32_t> scaled(const std::vector<uint8_t> &rgba, int sw, int sh, int w, int h) {
    std::vector<int> x0(w + 1), y0(h + 1);
    for (int x = 0; x <= w; x++) x0[x] = int(int64_t(x) * sw / w);
    for (int y = 0; y <= h; y++) y0[y] = int(int64_t(y) * sh / h);
    std::vector<uint32_t> out(size_t(w) * h);
    std::vector<uint32_t> sums(size_t(w) * 4);  // one output row: alpha-weighted r, g, b, and alpha
    std::vector<uint32_t> counts(w);
    for (int y = 0; y < h; y++) {
        std::fill(sums.begin(), sums.end(), 0);
        int ya = y0[y], yb = std::max(y0[y + 1], ya + 1);
        for (int sy = ya; sy < yb && sy < sh; sy++) {
            const uint8_t *row = rgba.data() + size_t(sy) * sw * 4;
            for (int x = 0; x < w; x++) {
                int xa = x0[x], xb = std::max(x0[x + 1], xa + 1);
                uint32_t r = 0, g = 0, b = 0, a = 0;
                for (const uint8_t *p = row + xa * 4, *end = row + std::min(xb, sw) * 4; p < end; p += 4) {
                    uint32_t alpha = p[3];
                    r += p[0] * alpha;
                    g += p[1] * alpha;
                    b += p[2] * alpha;
                    a += alpha;
                }
                uint32_t *s = &sums[size_t(x) * 4];
                s[0] += r; s[1] += g; s[2] += b; s[3] += a;
            }
        }
        for (int x = 0; x < w; x++) {
            int xa = x0[x], xb = std::max(x0[x + 1], xa + 1);
            uint32_t n = uint32_t((std::min(xb, sw) - xa) * (std::min(yb, sh) - ya));
            const uint32_t *s = &sums[size_t(x) * 4];
            uint32_t a = n ? (s[3] + n / 2) / n : 0;
            uint32_t pixel = 0;
            if (a && s[3]) {
                uint32_t r = (s[0] + s[3] / 2) / s[3], g = (s[1] + s[3] / 2) / s[3], b = (s[2] + s[3] / 2) / s[3];
                pixel = (a << 24) | (r << 16) | (g << 8) | b;
            }
            out[size_t(y) * w + x] = pixel;
        }
    }
    return out;
}

Frames video_frames(const uint8_t *data, size_t size, int px) {
    WebM webm = read_webm(data, size);
    if (webm.blocks.empty()) throw std::runtime_error("no frames in the WebM");
    // Which frames are kept is known from their times: at most FPS a second, up to MAX_SECONDS
    std::vector<bool> keep(webm.blocks.size(), false);
    size_t last = 0;
    double next_time = 0;
    for (size_t i = 0; i < webm.blocks.size(); i++) {
        double seconds = webm.blocks[i].ms / 1000;
        if (seconds > MAX_SECONDS) break;
        last = i + 1;
        if (seconds + 1e-6 < next_time) continue;
        keep[i] = true;
        next_time = seconds + 1.0 / FPS;
    }
    // Every frame is decoded (later ones build on it), only the kept ones are converted. The
    // transparency stream is decoded meanwhile on a second thread (the phone has 4 cores), which
    // hands each kept frame's transparency over through a short queue (a few frames: memory).
    std::mutex lock;
    std::condition_variable changed;
    std::deque<std::pair<size_t, Alpha>> ready;
    bool alpha_done = false, stop = false;
    std::thread transparency([&] {
        try {
            std::unique_ptr<Decoder> decoder;
            for (size_t i = 0; i < last; i++) {
                const Block &b = webm.blocks[i];
                if (!b.alpha) continue;
                if (!decoder) decoder = std::make_unique<Decoder>();
                vpx_image_t *a = decoder->decode(b.alpha, b.alpha_size);
                if (!a || !keep[i]) continue;
                Alpha out;
                out.width = int(a->d_w);
                out.height = int(a->d_h);
                out.plane.resize(size_t(out.width) * out.height);
                for (int y = 0; y < out.height; y++)
                    std::memcpy(out.plane.data() + size_t(y) * out.width, a->planes[0] + y * a->stride[0], size_t(out.width));
                std::unique_lock<std::mutex> l(lock);
                changed.wait(l, [&] { return ready.size() < 4 || stop; });
                if (stop) break;
                ready.emplace_back(i, std::move(out));
                changed.notify_all();
            }
        } catch (...) {
            // Frames without it stay opaque
        }
        std::lock_guard<std::mutex> l(lock);
        alpha_done = true;
        changed.notify_all();
    });
    // Its transparency for frame i, or null when the stream has none for it
    auto alpha_for = [&](size_t i, Alpha &out) {
        std::unique_lock<std::mutex> l(lock);
        while (true) {
            while (!ready.empty() && ready.front().first < i) ready.pop_front();
            if (!ready.empty() && ready.front().first == i) {
                out = std::move(ready.front().second);
                ready.pop_front();
                changed.notify_all();
                return true;
            }
            if (!ready.empty() || alpha_done) return false;  // past i, or no more
            changed.wait(l);
        }
    };
    auto finish = [&] {
        {
            std::lock_guard<std::mutex> l(lock);
            stop = true;
            changed.notify_all();
        }
        transparency.join();
    };
    Frames f;
    try {
        Decoder picture;
        Alpha alpha;
        for (size_t i = 0; i < last; i++) {
            const Block &b = webm.blocks[i];
            vpx_image_t *image = picture.decode(b.frame, b.frame_size);
            if (!image || !keep[i]) continue;
            int w = int(image->d_w), h = int(image->d_h);
            bool has = b.alpha && alpha_for(i, alpha);
            if (f.pictures.empty()) fit(webm.width ? webm.width : w, webm.height ? webm.height : h, px, f.width, f.height);
            f.pictures.push_back(scaled(to_rgba(image, has ? &alpha : nullptr), w, h, f.width, f.height));
            f.times.push_back(b.ms);
        }
    } catch (...) {
        finish();
        throw;
    }
    finish();
    f.end = f.times.empty() ? 0 : f.times.back() + 1000.0 / FPS;
    return f;
}

// ---- slimming and writing ----

struct Kept {
    std::vector<const std::vector<uint32_t> *> pictures;
    std::vector<int> durations;  // ms
};

// The frames kept at fps (from the FPS ones, by their times), with their durations
Kept at_rate(const Frames &f, int fps) {
    Kept k;
    std::vector<double> times;
    double next_time = 0;
    for (size_t i = 0; i < f.pictures.size(); i++) {
        if (f.times[i] + 1e-6 >= next_time) {
            k.pictures.push_back(&f.pictures[i]);
            times.push_back(f.times[i]);
            next_time = f.times[i] + 1000.0 / fps;
        }
    }
    for (size_t i = 0; i < times.size(); i++) {
        double until = i + 1 < times.size() ? times[i + 1] : f.end;
        k.durations.push_back(std::max(20, int(std::lround(until - times[i]))));
    }
    return k;
}

bool same(const std::vector<uint32_t> &a, const std::vector<uint32_t> &b) {
    uint64_t sums[4] = {0, 0, 0, 0};
    for (size_t i = 0; i < a.size(); i++) {
        uint32_t x = a[i], y = b[i];
        for (int c = 0; c < 4; c++) {
            int d = int((x >> (c * 8)) & 255) - int((y >> (c * 8)) & 255);
            sums[c] += uint64_t(d < 0 ? -d : d);
        }
    }
    for (uint64_t s : sums) if (double(s) / double(a.size()) >= SAME_FRAME) return false;
    return true;
}

// A frame (almost) the same as the one before is dropped; the one before shows longer
Kept merge_repeats(const Kept &in) {
    Kept k;
    for (size_t i = 0; i < in.pictures.size(); i++) {
        if (!k.pictures.empty() && same(*k.pictures.back(), *in.pictures[i])) {
            k.durations.back() += in.durations[i];
        } else {
            k.pictures.push_back(in.pictures[i]);
            k.durations.push_back(in.durations[i]);
        }
    }
    return k;
}

std::vector<uint8_t> to_webp(const Kept &k, int w, int h) {
    WebPAnimEncoderOptions options;
    WebPConfig config;
    if (!WebPAnimEncoderOptionsInit(&options) || !WebPConfigInit(&config)) throw std::runtime_error("libwebp");
    options.anim_params.loop_count = 0;
    config.quality = QUALITY;
    config.method = METHOD;
    WebPAnimEncoder *encoder = WebPAnimEncoderNew(w, h, &options);
    if (!encoder) throw std::runtime_error("libwebp");
    int timestamp = 0;
    bool ok = true;
    for (size_t i = 0; i < k.pictures.size() && ok; i++) {
        WebPPicture picture;
        WebPPictureInit(&picture);
        picture.use_argb = 1;
        picture.width = w;
        picture.height = h;
        ok = WebPPictureAlloc(&picture);
        if (ok) {
            for (int y = 0; y < h; y++)
                std::memcpy(picture.argb + size_t(y) * picture.argb_stride, k.pictures[i]->data() + size_t(y) * w, size_t(w) * 4);
            ok = WebPAnimEncoderAdd(encoder, &picture, timestamp, &config);
        }
        WebPPictureFree(&picture);
        timestamp += k.durations[i];
    }
    WebPData data;
    WebPDataInit(&data);
    ok = ok && WebPAnimEncoderAdd(encoder, nullptr, timestamp, nullptr) && WebPAnimEncoderAssemble(encoder, &data);
    std::vector<uint8_t> out;
    if (ok) out.assign(data.bytes, data.bytes + data.size);
    WebPDataClear(&data);
    WebPAnimEncoderDelete(encoder);
    if (!ok) throw std::runtime_error("couldn't write the WebP");
    return out;
}

std::vector<uint8_t> animate(const uint8_t *data, size_t size, int kind, int px) {
    Slot slot;
    auto started = std::chrono::steady_clock::now();
    auto ms = [&] { return long(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started).count()); };
    Frames f = kind == 1 ? lottie_frames(data, size, px) : video_frames(data, size, px);
    long drawn = ms();
    if (f.pictures.empty()) return {};
    double budget = BUDGET_144 * (px / 144.0) * (px / 144.0);
    std::vector<uint8_t> webp;
    size_t first = 0;
    int fps = FPS;
    std::vector<int> rates = {FPS};
    rates.insert(rates.end(), std::begin(SLOWER_FPS), std::end(SLOWER_FPS));
    for (int rate : rates) {
        fps = rate;
        webp = to_webp(merge_repeats(at_rate(f, rate)), f.width, f.height);
        if (!first) first = webp.size();
        if (webp.size() <= budget) break;
    }
    LOG("%s sticker at %d px: %zu frames drawn in %ld ms, %zu KB written in %ld ms", kind == 1 ? "Lottie" : "Video",
        px, f.pictures.size(), drawn, webp.size() / 1024, ms() - drawn);
    if (fps != FPS) {
        LOG("Slimmed a %s sticker at %d px: %zu KB at %d fps -> %zu KB at %d fps", kind == 1 ? "Lottie" : "video",
            px, first / 1024, FPS, webp.size() / 1024, fps);
    }
    return webp;
}

}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_q43b_tgflip_StickerAnimator_animate(JNIEnv *env, jclass, jbyteArray data, jint kind, jint size) {
    jsize length = env->GetArrayLength(data);
    std::vector<uint8_t> input(static_cast<size_t>(length));
    env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte *>(input.data()));
    try {
        std::vector<uint8_t> webp = animate(input.data(), input.size(), kind, size);
        if (webp.empty()) return nullptr;
        jbyteArray out = env->NewByteArray(jsize(webp.size()));
        if (out) env->SetByteArrayRegion(out, 0, jsize(webp.size()), reinterpret_cast<const jbyte *>(webp.data()));
        return out;
    } catch (const std::exception &e) {
        LOG("Couldn't animate a %s sticker: %s", kind == 1 ? "Lottie" : "video", e.what());
    } catch (...) {
        LOG("Couldn't animate a sticker");
    }
    return nullptr;
}
