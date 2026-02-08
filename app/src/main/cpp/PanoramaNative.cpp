#include <jni.h>
#include <vector>
#include <android/log.h>
#include <opencv2/stitching.hpp>
#include <opencv2/stitching/warpers.hpp>
#include <opencv2/stitching/detail/warpers.hpp>
#include <opencv2/stitching/detail/matchers.hpp>
#include <opencv2/stitching/detail/blenders.hpp>
#include <opencv2/stitching/detail/camera.hpp>
#include <opencv2/stitching/detail/matchers.hpp>

namespace {
constexpr const char *LOG_TAG = "PanoramaNative";

inline void logError(const char *message) {
    __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "%s", message);
}
} // namespace

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_chonline_PanoramaStitcher_nativeStitch(
        JNIEnv *env,
        jclass /*clazz*/,
        jlongArray imageMatAddresses,
        jlong panoramaAddress
) {
    if (panoramaAddress == 0) {
        logError("Panorama Mat address is null");
        return static_cast<jint>(cv::Stitcher::ERR_NEED_MORE_IMGS);
    }

    jsize count = env->GetArrayLength(imageMatAddresses);
    if (count < 2) {
        logError("Need at least two frames for stitching");
        return static_cast<jint>(cv::Stitcher::ERR_NEED_MORE_IMGS);
    }

    std::vector<cv::Mat> images;
    images.reserve(count);

    jboolean isCopy = JNI_FALSE;
    jlong *addresses = env->GetLongArrayElements(imageMatAddresses, &isCopy);
    if (addresses == nullptr) {
        logError("Failed to access image address array");
        return static_cast<jint>(cv::Stitcher::ERR_NEED_MORE_IMGS);
    }

    for (jsize i = 0; i < count; ++i) {
        auto *matPtr = reinterpret_cast<cv::Mat *>(addresses[i]);
        if (matPtr == nullptr || matPtr->empty()) {
            env->ReleaseLongArrayElements(imageMatAddresses, addresses, JNI_ABORT);
            logError("Encountered null or empty Mat during stitching");
            return static_cast<jint>(cv::Stitcher::ERR_NEED_MORE_IMGS);
        }
        images.emplace_back(*matPtr);
    }

    env->ReleaseLongArrayElements(imageMatAddresses, addresses, JNI_ABORT);

    auto *panoramaMat = reinterpret_cast<cv::Mat *>(panoramaAddress);
    cv::Stitcher::Status status = cv::Stitcher::ERR_NEED_MORE_IMGS;

    try {
        cv::detail::OrbFeaturesFinder featureFinder(
                cv::Size(3, 1),
                cv::Size(1, 1),
                1500
        );
        for (size_t i = 0; i < images.size(); ++i) {
            cv::detail::ImageFeatures feats;
            featureFinder(images[i], feats);
            const size_t kpCount = feats.keypoints.size();
            __android_log_print(
                    ANDROID_LOG_DEBUG,
                    LOG_TAG,
                    "Frame %zu keypoints=%zu",
                    i,
                    kpCount
            );
            if (kpCount < 40) {
                __android_log_print(
                        ANDROID_LOG_WARN,
                        LOG_TAG,
                        "Frame %zu has low texture (%zu kp)",
                        i,
                        kpCount
                );
            }
        }
        featureFinder.collectGarbage();
    } catch (const cv::Exception &e) {
        __android_log_print(
                ANDROID_LOG_WARN,
                LOG_TAG,
                "Keypoint diagnostic failed: %s",
                e.what()
        );
    }

    try {
        cv::Ptr<cv::Stitcher> stitcher = cv::Stitcher::create(cv::Stitcher::PANORAMA);
        stitcher->setPanoConfidenceThresh(0.2);
        stitcher->setWaveCorrection(true);
        stitcher->setWaveCorrectKind(cv::detail::WAVE_CORRECT_HORIZ);

        try {
            auto warper = cv::makePtr<cv::CylindricalWarper>();
            stitcher->setWarper(warper);
        } catch (const cv::Exception &e) {
            __android_log_print(ANDROID_LOG_WARN, LOG_TAG, "Warper setup failed: %s", e.what());
        }

        stitcher->setRegistrationResol(0.6);
        stitcher->setSeamEstimationResol(0.05);
        stitcher->setCompositingResol(1);

        cv::Ptr<cv::detail::FeaturesMatcher> matcher =
                cv::makePtr<cv::detail::BestOf2NearestMatcher>(false, 0.25f, 4, 6);
        stitcher->setFeaturesMatcher(matcher);

        cv::Ptr<cv::detail::SeamFinder> seamFinder =
                cv::makePtr<cv::detail::GraphCutSeamFinder>(cv::detail::GraphCutSeamFinderBase::COST_COLOR);
        stitcher->setSeamFinder(seamFinder);

        cv::Ptr<cv::detail::ExposureCompensator> compensator =
                cv::detail::ExposureCompensator::createDefault(cv::detail::ExposureCompensator::CHANNELS);
        stitcher->setExposureCompensator(compensator);

        status = stitcher->stitch(images, *panoramaMat);
    } catch (const cv::Exception &e) {
        __android_log_print(
                ANDROID_LOG_ERROR,
                LOG_TAG,
                "OpenCV exception in stitch: %s",
                e.what()
        );
        status = cv::Stitcher::ERR_HOMOGRAPHY_EST_FAIL;
    } catch (...) {
        logError("Unknown exception during stitching");
        status = cv::Stitcher::ERR_NEED_MORE_IMGS;
    }

    return static_cast<jint>(status);
}

