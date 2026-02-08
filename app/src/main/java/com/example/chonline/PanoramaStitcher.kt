package com.example.chonline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.content.ContentValues
import android.media.MediaScannerConnection
import androidx.exifinterface.media.ExifInterface
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.DMatch
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Класс для склейки нескольких изображений в одну 180° панораму с простым перекрытием
 */
class PanoramaStitcher {

    private val TAG = "PanoramaStitcher"
    
    companion object {
        @Volatile
        private var isOpenCVInitialized = false

        private val isNativeLibraryLoaded: Boolean = run {
            try {
                System.loadLibrary("panorama_stitcher")
                Log.d("PanoramaStitcher", "Native panorama library loaded")
                true
            } catch (e: UnsatisfiedLinkError) {
                Log.e("PanoramaStitcher", "Не удалось загрузить нативную библиотеку", e)
                false
            }
        }

        private const val MAX_INPUT_WIDTH = 1600
        private const val MAX_INPUT_HEIGHT = 1600
        private const val OVERLAP_FRACTION = 0.25f
        private const val MAX_VERTICAL_SHIFT = 40
        private const val HOMOGRAPHY_MIN_MATCHES = 25
        private const val LOOP_SEAM_FRACTION = 0.05f
        private const val NATIVE_MAX_INPUT_WIDTH = 900
        private const val STITCHER_OK = 0
        
        /**
         * Инициализировать OpenCV (вызывается при первом использовании)
         */
        fun initializeOpenCV(): Boolean {
            if (!isOpenCVInitialized) {
                synchronized(this) {
                    if (!isOpenCVInitialized) {
                        isOpenCVInitialized = OpenCVLoader.initDebug()
                        if (isOpenCVInitialized) {
                            Log.d("PanoramaStitcher", "OpenCV успешно инициализирован")
                        } else {
                            Log.e("PanoramaStitcher", "Не удалось инициализировать OpenCV")
                        }
                    }
                }
            }
            return isOpenCVInitialized
        }

        @JvmStatic
        private external fun nativeStitch(imageMatAddrs: LongArray, panoramaAddr: Long): Int
    }

    /**
     * Склеить несколько изображений в одну панораму (простое наложение)
     */
    suspend fun stitchPanorama(
        imageUris: List<Uri>,
        context: Context
    ): Uri? = withContext(Dispatchers.IO) {
        try {
            if (imageUris.isEmpty()) {
                Log.e(TAG, "Список изображений пуст")
                return@withContext null
            }

            Log.d(TAG, "Начало склейки ${imageUris.size} изображений с использованием OpenCV")

            if (!initializeOpenCV()) {
                Log.e(TAG, "Не удалось инициализировать OpenCV")
                return@withContext null
            }

            val bitmaps = imageUris.mapIndexedNotNull { index, uri ->
                val bmp = loadBitmapForStitching(context, uri)
                bmp?.also {
                    Log.d(TAG, "Загружено изображение #$index: ${it.width}x${it.height}")
                }
            }

            if (bitmaps.isEmpty()) {
                Log.e(TAG, "Не удалось загрузить изображения")
                return@withContext null
            }

            if (bitmaps.size == 1) {
                val singleBitmap = bitmaps[0]
                val mat = Mat()
                Utils.bitmapToMat(singleBitmap, mat)
                val uri = saveMatAsUri(context, mat)
                mat.release()
                singleBitmap.recycle()
                return@withContext uri
            }

            val targetWidth = bitmaps.minOf { it.width }
            val targetHeight = bitmaps.minOf { it.height }

            val resized = bitmaps.map { bmp ->
                if (bmp.width != targetWidth || bmp.height != targetHeight) {
                    Bitmap.createScaledBitmap(bmp, targetWidth, targetHeight, true).also {
                        bmp.recycle()
                    }
                } else {
                    bmp
                }
            }

            val preparedBitmaps = alignClosingFrame(resized)

            val panoramaMat = stitchWithStitcher(preparedBitmaps) ?: run {
                Log.w(TAG, "OpenCV Stitcher не справился, возвращаемся к простому наложению")
                stitchWithLinearOverlap(preparedBitmaps)
            }

            preparedBitmaps.forEach { it.recycle() }

            val seamAlignedPanorama = applyLoopClosingBlend(panoramaMat).also {
                panoramaMat.release()
            }

            val croppedPanorama = cropBlackBorders(seamAlignedPanorama).also {
                seamAlignedPanorama.release()
            }

            Log.d(TAG, "Панорама успешно склеена. Размер: ${croppedPanorama.width()}x${croppedPanorama.height()}")

            val outputUri = saveMatAsUri(context, croppedPanorama)
            croppedPanorama.release()

            Log.d(TAG, "Панорама успешно сохранена: $outputUri")
            outputUri
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка при склейке панорамы: ${e.message}", e)
            null
        }
    }

    private fun stitchWithStitcher(bitmaps: List<Bitmap>): Mat? {
        if (bitmaps.size < 2 || !isNativeLibraryLoaded) {
            if (!isNativeLibraryLoaded) {
                Log.w(TAG, "Нативная библиотека Stitcher недоступна, используем fallback")
            }
            return null
        }

        val sourceMats = ArrayList<Mat>(bitmaps.size)
        val panorama = Mat()

        return try {
            bitmaps.forEachIndexed { index, bitmap ->
                val rgba = Mat()
                Utils.bitmapToMat(bitmap, rgba)
                val bgr = Mat()
                Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                rgba.release()

                val finalMat = if (bgr.cols() > NATIVE_MAX_INPUT_WIDTH) {
                    val scale = NATIVE_MAX_INPUT_WIDTH.toDouble() / bgr.cols().toDouble()
                    val newHeight = (bgr.rows() * scale).roundToInt().coerceAtLeast(1)
                    val resized = Mat()
                    Imgproc.resize(
                        bgr,
                        resized,
                        Size(NATIVE_MAX_INPUT_WIDTH.toDouble(), newHeight.toDouble()),
                        0.0,
                        0.0,
                        Imgproc.INTER_AREA
                    )
                    bgr.release()
                    resized
                } else {
                    bgr
                }

                sourceMats.add(finalMat)
                Log.d(TAG, "Stitcher input frame #$index -> ${finalMat.cols()}x${finalMat.rows()}")
            }

            val addresses = LongArray(sourceMats.size) { sourceMats[it].nativeObj }
            val status = nativeStitch(addresses, panorama.nativeObj)
            if (status == STITCHER_OK && !panorama.empty()) {
                Log.d(TAG, "Native Stitcher OK: ${panorama.cols()}x${panorama.rows()}")
                panorama
            } else {
                Log.w(TAG, "Native Stitcher завершился со статусом $status")
                panorama.release()
                null
            }
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Ошибка загрузки нативного Stitcher: ${e.message}", e)
            panorama.release()
            null
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка в нативном Stitcher: ${e.message}", e)
            panorama.release()
            null
        } finally {
            sourceMats.forEach { it.release() }
        }
    }

    private fun stitchWithLinearOverlap(bitmaps: List<Bitmap>): Mat {
        require(bitmaps.isNotEmpty()) { "Список изображений пуст" }

        val targetWidth = bitmaps[0].width
        val targetHeight = bitmaps[0].height

        val overlapWidth = (targetWidth * OVERLAP_FRACTION).roundToInt().coerceIn(1, targetWidth - 1)
        val stepWidth = targetWidth - overlapWidth
        val panoramaWidth = targetWidth + stepWidth * (bitmaps.size - 1)

        val outputPixels = IntArray(panoramaWidth * targetHeight) { Color.BLACK }
        val tempRow = IntArray(targetWidth)

        for (y in 0 until targetHeight) {
            bitmaps[0].getPixels(tempRow, 0, targetWidth, 0, y, targetWidth, 1)
            tempRow.copyInto(outputPixels, y * panoramaWidth)
        }

        val offsets = computeOffset(bitmaps[0], bitmaps[1], overlapWidth)
        val shiftX = offsets.first
        val shiftY = offsets.second
        Log.d(TAG, "Базовый сдвиг: dx=$shiftX dy=$shiftY")

        var currentX = targetWidth
        var accumulatedY = shiftY

        for (i in 1 until bitmaps.size) {
            val bmp = bitmaps[i]

            val nonOverlapStartX = currentX + shiftX
            val overlapStartX = nonOverlapStartX - overlapWidth

            for (y in 0 until targetHeight) {
                val destY = (y + accumulatedY).coerceIn(0, targetHeight - 1)
                bmp.getPixels(tempRow, 0, targetWidth, 0, y, targetWidth, 1)

                val overlapIndex = destY * panoramaWidth + overlapStartX
                blendOverlap(
                    basePixels = outputPixels,
                    baseIndex = overlapIndex,
                    newRow = tempRow,
                    overlapWidth = overlapWidth
                )

                val nonOverlapIndex = destY * panoramaWidth + nonOverlapStartX
                val length = targetWidth - overlapWidth
                if (length > 0) {
                    tempRow.copyInto(
                        destination = outputPixels,
                        destinationOffset = nonOverlapIndex,
                        startIndex = overlapWidth,
                        endIndex = targetWidth
                    )
                }
            }

            currentX += stepWidth + shiftX
            accumulatedY += shiftY
        }

        val outputBitmap = Bitmap.createBitmap(panoramaWidth, targetHeight, Bitmap.Config.ARGB_8888)
        outputBitmap.setPixels(outputPixels, 0, panoramaWidth, 0, 0, panoramaWidth, targetHeight)

        val outputMat = Mat()
        Utils.bitmapToMat(outputBitmap, outputMat)
        outputBitmap.recycle()

        return outputMat
    }

    private fun computeOffset(first: Bitmap, second: Bitmap, overlapWidth: Int): Pair<Int, Int> {
        val height = first.height
        val roiWidth = overlapWidth
        val roiHeight = min(height, 128)
        val startY = (height - roiHeight) / 2

        val firstOverlap = Bitmap.createBitmap(first, first.width - roiWidth, startY, roiWidth, roiHeight)
        val secondOverlap = Bitmap.createBitmap(second, 0, startY, roiWidth, roiHeight)

        val matFirst = Mat()
        val matSecond = Mat()
        Utils.bitmapToMat(firstOverlap, matFirst)
        Utils.bitmapToMat(secondOverlap, matSecond)
        firstOverlap.recycle()
        secondOverlap.recycle()

        Imgproc.cvtColor(matFirst, matFirst, Imgproc.COLOR_BGR2GRAY)
        Imgproc.cvtColor(matSecond, matSecond, Imgproc.COLOR_BGR2GRAY)

        val resultCols = matFirst.cols() - matSecond.cols() + 1
        val resultRows = matFirst.rows() - matSecond.rows() + 1
        val result = Mat(resultRows, resultCols, CvType.CV_32FC1)

        Imgproc.matchTemplate(matFirst, matSecond, result, Imgproc.TM_CCOEFF_NORMED)
        val mmr = Core.minMaxLoc(result)
        val bestX = mmr.maxLoc.x.roundToInt()
        val bestY = mmr.maxLoc.y.roundToInt()

        matFirst.release()
        matSecond.release()
        result.release()

        val dx = bestX - (matFirst.cols() - matSecond.cols())
        val dy = (bestY - resultRows / 2).coerceIn(-MAX_VERTICAL_SHIFT, MAX_VERTICAL_SHIFT)
        return Pair(dx, dy)
    }

    private fun applyLoopClosingBlend(source: Mat, seamFraction: Float = LOOP_SEAM_FRACTION): Mat {
        return try {
            val width = source.cols()
            val height = source.rows()
            if (width <= 0 || height <= 0) {
                return source.clone()
            }

            val seamWidth = (width * seamFraction)
                .roundToInt()
                .coerceIn(4, width / 3)

            if (seamWidth <= 4 || width - seamWidth <= 0) {
                return source.clone()
            }

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(source, bitmap)

            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

            val dx = estimateSeamShift(pixels, width, height, seamWidth)
            if (dx != 0) {
                Log.d(TAG, "Loop seam shift detected: dx=$dx")
                shiftColumns(pixels, width, height, dx)
            }

            val denom = (seamWidth - 1).coerceAtLeast(1)
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until seamWidth) {
                    val leftIndex = rowOffset + x
                    val rightIndex = rowOffset + (width - seamWidth + x)
                    if (rightIndex in pixels.indices) {
                        val alpha = x.toFloat() / denom
                        pixels[leftIndex] = blendColors(pixels[leftIndex], pixels[rightIndex], alpha)
                    }
                }
            }

            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)

            val croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, width - seamWidth, height)
            val result = Mat()
            Utils.bitmapToMat(croppedBitmap, result)

            bitmap.recycle()
            croppedBitmap.recycle()

            Log.d(TAG, "Loop seam blended and cropped: seamWidth=$seamWidth, newWidth=${result.cols()}")
            result
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось сгладить шов: ${e.message}")
            source.clone()
        }
    }

    private fun estimateSeamShift(pixels: IntArray, width: Int, height: Int, seamWidth: Int): Int {
        if (width <= seamWidth) return 0

        val overlapWidth = seamWidth.coerceAtLeast(8)
        val firstBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val secondBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        firstBitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        secondBitmap.setPixels(pixels, 0, width, 0, 0, width, height)

        val leftBitmap = Bitmap.createBitmap(firstBitmap, 0, 0, overlapWidth, height)
        val rightBitmap = Bitmap.createBitmap(secondBitmap, width - overlapWidth, 0, overlapWidth, height)

        val leftMat = Mat()
        val rightMat = Mat()
        Utils.bitmapToMat(leftBitmap, leftMat)
        Utils.bitmapToMat(rightBitmap, rightMat)
        Imgproc.cvtColor(leftMat, leftMat, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.cvtColor(rightMat, rightMat, Imgproc.COLOR_RGBA2GRAY)

        val resultCols = leftMat.cols() - rightMat.cols() + 1
        val resultRows = leftMat.rows() - rightMat.rows() + 1
        val result = Mat(resultRows, resultCols, CvType.CV_32FC1)
        Imgproc.matchTemplate(leftMat, rightMat, result, Imgproc.TM_CCOEFF_NORMED)
        val mmr = Core.minMaxLoc(result)
        val bestX = mmr.maxLoc.x.roundToInt()

        leftBitmap.recycle()
        rightBitmap.recycle()
        firstBitmap.recycle()
        secondBitmap.recycle()
        leftMat.release()
        rightMat.release()
        result.release()

        return bestX - overlapWidth
    }

    private fun shiftColumns(pixels: IntArray, width: Int, height: Int, dx: Int) {
        val shift = dx.mod(width)
        if (shift == 0) return

        val temp = IntArray(width)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val newX = (x + shift + width) % width
                temp[newX] = pixels[rowOffset + x]
            }
            for (x in 0 until width) {
                pixels[rowOffset + x] = temp[x]
            }
        }
    }

    private fun blendColors(left: Int, right: Int, alpha: Float): Int {
        val clamped = alpha.coerceIn(0f, 1f)
        val inv = 1f - clamped

        val lr = Color.red(left)
        val lg = Color.green(left)
        val lb = Color.blue(left)

        val rr = Color.red(right)
        val rg = Color.green(right)
        val rb = Color.blue(right)

        val r = (lr * inv + rr * clamped).roundToInt().coerceIn(0, 255)
        val g = (lg * inv + rg * clamped).roundToInt().coerceIn(0, 255)
        val b = (lb * inv + rb * clamped).roundToInt().coerceIn(0, 255)

        return Color.argb(255, r, g, b)
    }

    private fun computeHomography(reference: Bitmap, candidate: Bitmap): Mat? {
        val refMat = Mat()
        val candMat = Mat()
        val keypointsRef = MatOfKeyPoint()
        val keypointsCand = MatOfKeyPoint()
        val descriptorsRef = Mat()
        val descriptorsCand = Mat()
        return try {
            Utils.bitmapToMat(reference, refMat)
            Utils.bitmapToMat(candidate, candMat)
            Imgproc.cvtColor(refMat, refMat, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.cvtColor(candMat, candMat, Imgproc.COLOR_RGBA2GRAY)

            val orb = ORB.create(4000)
            orb.detectAndCompute(refMat, Mat(), keypointsRef, descriptorsRef)
            orb.detectAndCompute(candMat, Mat(), keypointsCand, descriptorsCand)

            if (descriptorsRef.empty() || descriptorsCand.empty()) {
                return null
            }

            val matcher = BFMatcher.create(Core.NORM_HAMMING, false)
            val knnMatches = ArrayList<MatOfDMatch>()
            matcher.knnMatch(descriptorsCand, descriptorsRef, knnMatches, 2)

            val goodMatches = ArrayList<org.opencv.core.DMatch>()
            for (mat in knnMatches) {
                val matches = mat.toArray()
                if (matches.size >= 2) {
                    val m1 = matches[0]
                    val m2 = matches[1]
                    if (m1.distance < 0.75f * m2.distance) {
                        goodMatches.add(m1)
                    }
                }
                mat.release()
            }
            matcher.clear()

            if (goodMatches.size < HOMOGRAPHY_MIN_MATCHES) {
                return null
            }

            val candPoints = ArrayList<Point>(goodMatches.size)
            val refPoints = ArrayList<Point>(goodMatches.size)
            val candArray = keypointsCand.toArray()
            val refArray = keypointsRef.toArray()
            goodMatches.forEach { match ->
                candPoints.add(candArray[match.queryIdx].pt)
                refPoints.add(refArray[match.trainIdx].pt)
            }

            val candMatPoints = MatOfPoint2f(*candPoints.toTypedArray())
            val refMatPoints = MatOfPoint2f(*refPoints.toTypedArray())
            val mask = Mat()
            val homography = Calib3d.findHomography(candMatPoints, refMatPoints, Calib3d.RANSAC, 4.0, mask)

            candMatPoints.release()
            refMatPoints.release()
            mask.release()
            if (homography.empty()) {
                homography.release()
                null
            } else {
                homography
            }
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось вычислить гомографию: ${e.message}")
            null
        } finally {
            refMat.release()
            candMat.release()
            keypointsRef.release()
            keypointsCand.release()
            descriptorsRef.release()
            descriptorsCand.release()
        }
    }

    private fun warpBitmapWithHomography(
        bitmap: Bitmap,
        homography: Mat,
        targetWidth: Int,
        targetHeight: Int
    ): Bitmap? {
        val sourceMat = Mat()
        val warpedMat = Mat()
        val rgba = Mat()
        return try {
            Utils.bitmapToMat(bitmap, sourceMat)
            Imgproc.cvtColor(sourceMat, sourceMat, Imgproc.COLOR_RGBA2BGR)

            Imgproc.warpPerspective(
                sourceMat,
                warpedMat,
                homography,
                org.opencv.core.Size(targetWidth.toDouble(), targetHeight.toDouble()),
                Imgproc.INTER_LINEAR
            )

            Imgproc.cvtColor(warpedMat, rgba, Imgproc.COLOR_BGR2RGBA)
            val resultBitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgba, resultBitmap)
            resultBitmap
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось применить гомографию: ${e.message}")
            null
        } finally {
            sourceMat.release()
            warpedMat.release()
            rgba.release()
        }
    }

    private fun alignClosingFrame(bitmaps: List<Bitmap>): List<Bitmap> {
        if (bitmaps.size < 2) return bitmaps

        val lastIndex = bitmaps.lastIndex
        val first = bitmaps.first()
        val previous = bitmaps[lastIndex - 1]
        val originalLast = bitmaps[lastIndex]
        var currentLast = originalLast
        var modified = false

        fun replaceBitmap(newBitmap: Bitmap) {
            if (currentLast !== newBitmap) {
                if (currentLast !== originalLast && !currentLast.isRecycled) {
                    currentLast.recycle()
                }
                currentLast = newBitmap
                modified = true
            }
        }

        computeHomography(previous, currentLast)?.let { homography ->
            warpBitmapWithHomography(currentLast, homography, previous.width, previous.height)?.let { warped ->
                replaceBitmap(warped)
            }
            homography.release()
        }

        if (first.width == currentLast.width && first.height == currentLast.height) {
            val overlapWidth = (first.width * OVERLAP_FRACTION)
                .roundToInt()
                .coerceIn(1, first.width - 1)
            val (dx, dy) = computeOffset(first, currentLast, overlapWidth)
            if (dx != 0 || dy != 0) {
                replaceBitmap(shiftBitmap(currentLast, dx, dy))
            }
        }

        return if (modified) {
            if (!originalLast.isRecycled && originalLast !== currentLast) {
                originalLast.recycle()
            }
            bitmaps.toMutableList().also { it[lastIndex] = currentLast }
        } else {
            bitmaps
        }
    }

    private fun shiftBitmap(source: Bitmap, dx: Int, dy: Int): Bitmap {
        val config = source.config ?: Bitmap.Config.ARGB_8888
        val shifted = Bitmap.createBitmap(source.width, source.height, config)
        val canvas = Canvas(shifted)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }

        canvas.drawBitmap(source, dx.toFloat(), dy.toFloat(), paint)

        if (dx != 0) {
            val fillWidth = abs(dx).coerceAtMost(source.width)
            val srcX = if (dx > 0) source.width - 1 else 0
            val srcRect = android.graphics.Rect(srcX, 0, srcX + 1, source.height)
            val dstRect = if (dx > 0) {
                android.graphics.Rect(0, 0, fillWidth, source.height)
            } else {
                android.graphics.Rect(source.width - fillWidth, 0, source.width, source.height)
            }
            canvas.drawBitmap(source, srcRect, dstRect, paint)
        }

        if (dy != 0) {
            val fillHeight = abs(dy).coerceAtMost(source.height)
            val srcY = if (dy > 0) source.height - 1 else 0
            val srcRect = android.graphics.Rect(0, srcY, source.width, srcY + 1)
            val dstRect = if (dy > 0) {
                android.graphics.Rect(0, 0, source.width, fillHeight)
            } else {
                android.graphics.Rect(0, source.height - fillHeight, source.width, source.height)
            }
            canvas.drawBitmap(source, srcRect, dstRect, paint)
        }

        return shifted
    }

    private fun blendOverlap(
        basePixels: IntArray,
        baseIndex: Int,
        newRow: IntArray,
        overlapWidth: Int
    ) {
        if (overlapWidth <= 0) return
        val denom = (overlapWidth - 1).coerceAtLeast(1)
        for (x in 0 until overlapWidth) {
            val alpha = x.toFloat() / denom
            val invAlpha = 1f - alpha
            val srcIndex = baseIndex + x
            if (srcIndex !in basePixels.indices) continue

            val existingColor = basePixels[srcIndex]
            val newColor = newRow.getOrNull(x) ?: continue

            val r = (Color.red(existingColor) * invAlpha + Color.red(newColor) * alpha).roundToInt().coerceIn(0, 255)
            val g = (Color.green(existingColor) * invAlpha + Color.green(newColor) * alpha).roundToInt().coerceIn(0, 255)
            val b = (Color.blue(existingColor) * invAlpha + Color.blue(newColor) * alpha).roundToInt().coerceIn(0, 255)
            basePixels[srcIndex] = Color.argb(255, r, g, b)
        }
    }

    private fun cropBlackBorders(src: Mat): Mat {
        val gray = Mat()
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY)
        Imgproc.threshold(gray, gray, 1.0, 255.0, Imgproc.THRESH_BINARY)

        val height = gray.rows()
        val width = gray.cols()

        var top = 0
        while (top < height) {
            val row = gray.row(top)
            val nonZero = Core.countNonZero(row)
            row.release()
            if (nonZero > 0) break
            top++
        }

        var bottom = height - 1
        while (bottom >= top) {
            val row = gray.row(bottom)
            val nonZero = Core.countNonZero(row)
            row.release()
            if (nonZero > 0) break
            bottom--
        }

        var left = 0
        while (left < width) {
            val col = gray.col(left)
            val nonZero = Core.countNonZero(col)
            col.release()
            if (nonZero > 0) break
            left++
        }

        var right = width - 1
        while (right >= left) {
            val col = gray.col(right)
            val nonZero = Core.countNonZero(col)
            col.release()
            if (nonZero > 0) break
            right--
        }

        gray.release()

        if (top >= bottom || left >= right) {
            return src.clone()
        }

        val rect = Rect(left, top, right - left + 1, bottom - top + 1)
        return Mat(src, rect).clone()
    }

    private fun loadBitmapForStitching(context: Context, uri: Uri): Bitmap? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawStream ->
                val exifRotation = context.contentResolver.openInputStream(uri)?.use { exifStream ->
                    val exif = ExifInterface(exifStream)
                    when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f

                val original = BitmapFactory.decodeStream(rawStream) ?: return null

                val rotated = if (exifRotation != 0f) {
                    val matrix = android.graphics.Matrix().apply { postRotate(exifRotation) }
                    Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true).also {
                        original.recycle()
                    }
                } else {
                    original
                }

                val resized = resizeWithinBounds(rotated, MAX_INPUT_WIDTH, MAX_INPUT_HEIGHT)
                if (resized != rotated) {
                    rotated.recycle()
                }
                resized
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка загрузки изображения: ${e.message}")
            null
        }
    }

    private fun resizeWithinBounds(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val scale = min(1.0, min(maxWidth.toDouble() / width, maxHeight.toDouble() / height))
        return if (scale < 0.999) {
            val scaled = Bitmap.createScaledBitmap(bitmap, (width * scale).roundToInt(), (height * scale).roundToInt(), true)
            scaled
        } else {
            bitmap
        }
    }

    private fun saveMatAsUri(context: Context, mat: Mat): Uri? {
        return try {
            val timestamp = System.currentTimeMillis()
            val formattedTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date(timestamp))
            val fileName = "PANO360_STITCHED_${formattedTimestamp}.jpg"
            val albumName = "Camera"
            val dcimCameraPath = "${Environment.DIRECTORY_DCIM}/$albumName/"

            val bitmap = Bitmap.createBitmap(mat.cols(), mat.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(mat, bitmap)

            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, dcimCameraPath)
                    put(MediaStore.Images.Media.BUCKET_DISPLAY_NAME, albumName)
                    put(
                        MediaStore.Images.Media.BUCKET_ID,
                        dcimCameraPath.lowercase(Locale.getDefault()).hashCode()
                    )
                    put(MediaStore.Images.Media.DATE_ADDED, timestamp / 1000)
                    put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
                    put(MediaStore.Images.Media.WIDTH, bitmap.width)
                    put(MediaStore.Images.Media.HEIGHT, bitmap.height)
                    put(MediaStore.Images.Media.ORIENTATION, 0)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)

                if (itemUri != null) {
                    resolver.openOutputStream(itemUri)?.use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)) {
                            throw IllegalStateException("Не удалось сохранить панораму в MediaStore")
                        }
                    } ?: run {
                        resolver.delete(itemUri, null, null)
                        throw IllegalStateException("Не удалось открыть OutputStream для MediaStore")
                    }

                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(itemUri, contentValues, null, null)

                    itemUri
                } else {
                    throw IllegalStateException("Не удалось создать запись в MediaStore")
                }
            } else {
                val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val dcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
                val cameraDir = File(dcimDir, albumName).apply {
                    if (!exists()) mkdirs()
                }
                val imageFile = File(cameraDir, fileName)

                FileOutputStream(imageFile).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)) {
                        throw IllegalStateException("Не удалось сохранить панораму в файл")
                    }
                }

                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(imageFile.absolutePath),
                    arrayOf("image/jpeg"),
                    null
                )

                Uri.fromFile(imageFile)
            }

            bitmap.recycle()
            uri
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка сохранения панорамы: ${e.message}", e)
            null
        }
    }
}
