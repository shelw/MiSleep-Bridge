package com.misleep.bridge.xiaomilogin

import com.misleep.bridge.data.local.LocalRoutePoint

/**
 * Parser for Xiaomi FDS sport GPS binaries (classic v1/v2/v3 and best effort).
 * Coordinates are stored exactly as decoded; no map offset is applied here.
 * The WGS-84 assumption must still be checked against a real Xiaomi track
 * before any AMap/GCJ-02 conversion is enabled.
 */
object XiaomiSportGpsParser {

    fun parsePoints(data: ByteArray): List<LocalRoutePoint> {
        val header = parseHeader(data) ?: return emptyList()
        val valid = decodeValidBits(header.dataValid, 8)
        val raw = when (header.version) {
            1 -> parseClassic(data, header, valid, 12)
            2 -> parseClassic(data, header, valid, 18)
            3 -> parseClassic(data, header, valid, 26)
            else -> parseBestEffort(data.copyOfRange(header.bodyOffset, data.size), valid)
        }
        return raw.mapIndexed { index, point ->
            LocalRoutePoint(
                seq = index,
                timeSec = point.timeSec,
                latitude = point.latitude,
                longitude = point.longitude,
                altitudeMeters = point.altitude?.toDouble(),
                horizontalAccuracyMeters = point.accuracy?.toDouble(),
                speedMps = point.speedMps?.toDouble(),
                gpsSource = point.gpsSource
            )
        }
    }

    private data class Header(
        val timeSec: Long,
        val tzQuarters: Int,
        val version: Int,
        val sportType: Int,
        val dataValid: ByteArray,
        val bodyOffset: Int
    )

    private data class Point(
        val timeSec: Long,
        val latitude: Double,
        val longitude: Double,
        val accuracy: Float?,
        val speedMps: Float?,
        val altitude: Float?,
        val hdop: Float?,
        val gpsSource: Int?
    )

    private fun parseHeader(data: ByteArray): Header? {
        if (data.size < 8) return null
        val time = u32le(data, 0)
        val tz = data[4].toInt()
        val version = data[5].toInt() and 0xFF
        val sportType = data[6].toInt() and 0xFF
        val validLen = when (version) {
            1, 2, 3, 4 -> 1
            5 -> 2
            else -> return null
        }
        if (data.size < 8 + validLen) return null
        return Header(
            timeSec = time,
            tzQuarters = tz,
            version = version,
            sportType = sportType,
            dataValid = data.copyOfRange(8, 8 + validLen),
            bodyOffset = 8 + validLen
        )
    }

    private fun parseClassic(
        data: ByteArray,
        header: Header,
        valid: BooleanArray,
        stride: Int
    ): List<Point> {
        if (header.dataValid[0].toInt() == 0 || !valid[0] || !valid[1] || !valid[2]) return emptyList()
        val length = data.size - header.bodyOffset
        val counted = length - 4
        val hasCount = counted >= 0 && run {
            val complete = counted / stride
            val count = u32le(data, header.bodyOffset)
            count == complete.toLong() || (counted % stride != 0 && count == complete + 1L)
        }
        val start = if (hasCount) header.bodyOffset + 4 else header.bodyOffset
        val out = ArrayList<Point>()
        var offset = start
        while (offset + stride <= data.size) {
            val time = u32le(data, offset)
            val lon = floatLe(data, offset + 4)
            val lat = floatLe(data, offset + 8)
            if (time !in header.timeSec..(header.timeSec + 86_400L)) {
                offset += stride
                continue
            }
            if (out.isNotEmpty() && time <= out.last().timeSec) {
                offset += stride
                continue
            }
            if (lon !in -180f..180f || lat !in -90f..90f || (lon == 0f && lat == 0f)) {
                offset += stride
                continue
            }
            val packed = if (header.version >= 2) u16le(data, offset + 16) else null
            fun optionalFloat(field: Int, position: Int): Float? =
                if (valid[field] && position + 4 <= stride) {
                    floatLe(data, offset + position).takeIf { it.isFinite() }
                } else {
                    null
                }
            out += Point(
                timeSec = time,
                latitude = lat.toDouble(),
                longitude = lon.toDouble(),
                accuracy = optionalFloat(3, 12)?.takeIf { it >= 0f },
                speedMps = if (packed != null && valid[4]) (packed ushr 4) / 10f else null,
                altitude = optionalFloat(6, 18),
                hdop = optionalFloat(7, 22)?.takeIf { it >= 0f },
                gpsSource = if (packed != null && valid[5]) packed and 0xF else null
            )
            offset += stride
        }
        return out
    }

    private fun parseBestEffort(body: ByteArray, valid: BooleanArray): List<Point> {
        val sizes = intArrayOf(4, 4, 4, 4, 2, 0, 4, 4)
        val recordSize = (0 until 8).sumOf { if (valid[it]) sizes[it] else 0 }
        if (recordSize <= 0) return emptyList()
        val direct = parseLoop(body, 0, valid, sizes, recordSize)
        if (direct.isNotEmpty()) return direct
        if (body.size >= 4) {
            val count = u32le(body, 0).toInt()
            if (count in 1..200_000 && 4 + count.toLong() * recordSize <= body.size) {
                return parseLoop(body, 4, valid, sizes, recordSize, count)
            }
        }
        return emptyList()
    }

    private fun parseLoop(
        body: ByteArray,
        start: Int,
        valid: BooleanArray,
        sizes: IntArray,
        recordSize: Int,
        maxRecords: Int = Int.MAX_VALUE
    ): List<Point> {
        val out = ArrayList<Point>()
        var off = start
        var n = 0
        while (off + recordSize <= body.size && n < maxRecords) {
            var p = off
            var time = 0L
            var lon = 0f
            var lat = 0f
            var acc: Float? = null
            var speed: Float? = null
            var alt: Float? = null
            var hdop: Float? = null
            for (field in 0 until 8) {
                if (!valid[field]) continue
                when (field) {
                    0 -> { time = u32le(body, p); p += 4 }
                    1 -> { lon = floatLe(body, p); p += 4 }
                    2 -> { lat = floatLe(body, p); p += 4 }
                    3 -> { acc = floatLe(body, p); p += 4 }
                    4 -> { speed = u16le(body, p) / 100f; p += 2 }
                    5 -> { /* flag only */ }
                    6 -> { alt = floatLe(body, p); p += 4 }
                    7 -> { hdop = floatLe(body, p); p += 4 }
                }
            }
            if (lat in -90f..90f && lon in -180f..180f && (lat != 0f || lon != 0f)) {
                out += Point(time, lat.toDouble(), lon.toDouble(), acc, speed, alt, hdop, null)
            }
            off += recordSize
            n++
        }
        return out
    }

    private fun decodeValidBits(data: ByteArray, fieldCount: Int): BooleanArray {
        val out = BooleanArray(fieldCount)
        for (i in 0 until fieldCount) {
            val byteIndex = i / 8
            val bitInByte = i % 8
            if (byteIndex >= data.size) break
            out[i] = (data[byteIndex].toInt() and (1 shl (7 - bitInByte))) != 0
        }
        if (out.none { it }) {
            out[0] = true; out[1] = true; out[2] = true
        }
        return out
    }

    private fun u32le(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun u16le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun floatLe(b: ByteArray, o: Int): Float {
        val bits = (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
        return Float.fromBits(bits)
    }
}
