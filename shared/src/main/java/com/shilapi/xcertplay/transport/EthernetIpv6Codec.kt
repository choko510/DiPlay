package com.shilapi.xcertplay.transport

/**
 * Untagged Ethernet II framing around IPv6 payloads, the shape NCM datagrams carry.
 *
 * The NCM data path moves raw Ethernet frames. This codec is the seam the later Android VPN layer
 * uses to exchange IPv6 packets with the phone; it does not create or own a network interface.
 */
object EthernetIpv6Codec {
    const val ETHERTYPE_IPV6 = 0x86dd
    const val MAC_BYTES = 6
    const val ETHERNET_HEADER_BYTES = 14
    const val IPV6_MTU_BYTES = 1500
    const val MAX_UNTAGGED_ETHERNET_FRAME_BYTES = ETHERNET_HEADER_BYTES + IPV6_MTU_BYTES

    private const val HEADER_BYTES = ETHERNET_HEADER_BYTES

    data class Ipv6Frame(
        val sourceMac: ByteArray,
        val destinationMac: ByteArray,
        val ipv6: ByteArray,
    )

    data class Ipv6FrameView(
        val sourceMac: ByteArray,
        val payloadOffset: Int,
        val payloadLength: Int,
    )

    /** Returns null for tagged frames, non-IPv6 frames, or truncated input. */
    fun parseIpv6(frame: ByteArray): Ipv6Frame? {
        if (frame.size < HEADER_BYTES || readU16(frame, 12) != ETHERTYPE_IPV6) return null
        return Ipv6Frame(
            sourceMac = frame.copyOfRange(6, 12),
            destinationMac = frame.copyOfRange(0, 6),
            ipv6 = frame.copyOfRange(HEADER_BYTES, frame.size),
        )
    }

    /** Returns an allocation-light view for callers that can consume the payload in place. */
    fun parseIpv6View(frame: ByteArray): Ipv6FrameView? {
        if (frame.size <= HEADER_BYTES || readU16(frame, 12) != ETHERTYPE_IPV6) return null
        return Ipv6FrameView(
            sourceMac = frame.copyOfRange(6, 12),
            payloadOffset = HEADER_BYTES,
            payloadLength = frame.size - HEADER_BYTES,
        )
    }

    fun isNeighborDiscovery(ipv6: ByteArray, offset: Int = 0, length: Int = ipv6.size - offset): Boolean =
        icmpv6Type(ipv6, offset, length)?.let {
            it in ICMPV6_ROUTER_SOLICITATION..ICMPV6_NEIGHBOR_ADVERTISEMENT
        } == true

    fun isNeighborResolution(ipv6: ByteArray, offset: Int = 0, length: Int = ipv6.size - offset): Boolean =
        icmpv6Type(ipv6, offset, length)?.let {
            it in ICMPV6_NEIGHBOR_SOLICITATION..ICMPV6_NEIGHBOR_ADVERTISEMENT
        } == true

    fun packetType(ipv6: ByteArray, offset: Int = 0, length: Int = ipv6.size - offset): String {
        val upperLayer = upperLayer(ipv6, offset, length) ?: return "OTHER"
        return when (upperLayer.protocol) {
            TCP_NEXT_HEADER -> "TCP"
            UDP_NEXT_HEADER -> "UDP"
            ICMPV6_NEXT_HEADER -> when (icmpv6Type(ipv6, offset, length)) {
                ICMPV6_ROUTER_SOLICITATION -> "NDP_RS"
                ICMPV6_ROUTER_ADVERTISEMENT -> "NDP_RA"
                ICMPV6_NEIGHBOR_SOLICITATION -> "NDP_NS"
                ICMPV6_NEIGHBOR_ADVERTISEMENT -> "NDP_NA"
                null -> "ICMPV6"
                else -> "ICMPV6_OTHER"
            }
            else -> "OTHER"
        }
    }

    private fun icmpv6Type(ipv6: ByteArray, offset: Int, length: Int): Int? {
        val upperLayer = upperLayer(ipv6, offset, length) ?: return null
        if (upperLayer.protocol != ICMPV6_NEXT_HEADER || upperLayer.offset >= upperLayer.end) return null
        return ipv6[upperLayer.offset].toInt() and 0xff
    }

    private fun upperLayer(ipv6: ByteArray, offset: Int, length: Int): UpperLayer? {
        if (
            offset < 0 || length < IPV6_HEADER_BYTES || length > ipv6.size - offset ||
            (ipv6[offset].toInt() ushr 4 and 0x0f) != 6
        ) return null
        val packetEnd = minOf(offset + length, offset + IPV6_HEADER_BYTES + readU16(ipv6, offset + IPV6_PAYLOAD_LENGTH_OFFSET))
        var nextHeader = ipv6[offset + IPV6_NEXT_HEADER_OFFSET].toInt() and 0xff
        var cursor = offset + IPV6_HEADER_BYTES
        repeat(MAX_EXTENSION_HEADERS) {
            when (nextHeader) {
                ICMPV6_NEXT_HEADER, TCP_NEXT_HEADER, UDP_NEXT_HEADER ->
                    return UpperLayer(nextHeader, cursor, packetEnd)
                HOP_BY_HOP_NEXT_HEADER, ROUTING_NEXT_HEADER, DESTINATION_OPTIONS_NEXT_HEADER -> {
                    if (cursor + 2 > packetEnd) return null
                    val extensionBytes = ((ipv6[cursor + 1].toInt() and 0xff) + 1) * 8
                    if (cursor + extensionBytes > packetEnd) return null
                    nextHeader = ipv6[cursor].toInt() and 0xff
                    cursor += extensionBytes
                }
                FRAGMENT_NEXT_HEADER -> {
                    if (cursor + FRAGMENT_HEADER_BYTES > packetEnd) return null
                    val fragmentOffset = readU16(ipv6, cursor + 2) and FRAGMENT_OFFSET_MASK
                    if (fragmentOffset != 0) return null
                    nextHeader = ipv6[cursor].toInt() and 0xff
                    cursor += FRAGMENT_HEADER_BYTES
                }
                AUTHENTICATION_NEXT_HEADER -> {
                    if (cursor + 2 > packetEnd) return null
                    val extensionBytes = ((ipv6[cursor + 1].toInt() and 0xff) + 2) * 4
                    if (cursor + extensionBytes > packetEnd) return null
                    nextHeader = ipv6[cursor].toInt() and 0xff
                    cursor += extensionBytes
                }
                else -> return null
            }
        }
        return null
    }

    private data class UpperLayer(val protocol: Int, val offset: Int, val end: Int)

    fun build(sourceMac: ByteArray, destinationMac: ByteArray, ipv6: ByteArray): ByteArray {
        require(sourceMac.size == MAC_BYTES) { "sourceMac must be $MAC_BYTES bytes" }
        require(destinationMac.size == MAC_BYTES) { "destinationMac must be $MAC_BYTES bytes" }
        require(ipv6.isNotEmpty()) { "ipv6 payload must not be empty" }

        val frame = ByteArray(HEADER_BYTES + ipv6.size)
        destinationMac.copyInto(frame, 0)
        sourceMac.copyInto(frame, 6)
        putU16(frame, 12, ETHERTYPE_IPV6)
        ipv6.copyInto(frame, HEADER_BYTES)
        return frame
    }

    /** Maps an IPv6 multicast destination to its Ethernet 33:33:xx:xx:xx:xx address. */
    fun multicastDestinationMac(ipv6: ByteArray): ByteArray? {
        if (ipv6.size < IPV6_HEADER_BYTES || (ipv6[0].toInt() ushr 4 and 0x0f) != 6) return null
        if ((ipv6[IPV6_DESTINATION_OFFSET].toInt() and 0xff) != 0xff) return null
        return byteArrayOf(
            0x33,
            0x33,
            ipv6[IPV6_DESTINATION_OFFSET + 12],
            ipv6[IPV6_DESTINATION_OFFSET + 13],
            ipv6[IPV6_DESTINATION_OFFSET + 14],
            ipv6[IPV6_DESTINATION_OFFSET + 15],
        )
    }

    /**
     * A TUN interface has no layer-2 address, so Android emits Neighbor Advertisements without a
     * Target Link-Layer Address option. Add the option required by the Ethernet peer and repair
     * the IPv6 payload length and ICMPv6 checksum.
     */
    fun addNeighborAdvertisementTargetMac(ipv6: ByteArray, hostMac: ByteArray): ByteArray {
        require(hostMac.size == MAC_BYTES) { "hostMac must be $MAC_BYTES bytes" }
        if (ipv6.size < ICMPV6_NA_MIN_BYTES || (ipv6[0].toInt() ushr 4 and 0x0f) != 6) return ipv6
        if ((ipv6[IPV6_NEXT_HEADER_OFFSET].toInt() and 0xff) != ICMPV6_NEXT_HEADER ||
            (ipv6[IPV6_HEADER_BYTES].toInt() and 0xff) != ICMPV6_NEIGHBOR_ADVERTISEMENT
        ) return ipv6

        val payloadBytes = readU16(ipv6, IPV6_PAYLOAD_LENGTH_OFFSET)
        if (payloadBytes < ICMPV6_NA_BYTES || IPV6_HEADER_BYTES + payloadBytes > ipv6.size) return ipv6
        var optionOffset = IPV6_HEADER_BYTES + ICMPV6_NA_BYTES
        val payloadEnd = IPV6_HEADER_BYTES + payloadBytes
        while (optionOffset + 2 <= payloadEnd) {
            val optionBytes = (ipv6[optionOffset + 1].toInt() and 0xff) * 8
            if (optionBytes == 0 || optionOffset + optionBytes > payloadEnd) break
            if ((ipv6[optionOffset].toInt() and 0xff) == ICMPV6_TARGET_LINK_LAYER_OPTION &&
                optionBytes >= 8
            ) {
                return ipv6.copyOf().also { result ->
                    hostMac.copyInto(result, optionOffset + 2)
                    writeIcmpv6Checksum(result)
                }
            }
            optionOffset += optionBytes
        }

        // The IPv6 payload length is 16 bits. Appending the 8-byte option must not wrap it to zero.
        if (payloadBytes > 0xffff - 8) return ipv6
        val result = ipv6.copyOf(payloadEnd + 8)
        result[IPV6_PAYLOAD_LENGTH_OFFSET] = ((payloadBytes + 8) ushr 8).toByte()
        result[IPV6_PAYLOAD_LENGTH_OFFSET + 1] = (payloadBytes + 8).toByte()
        result[payloadEnd] = ICMPV6_TARGET_LINK_LAYER_OPTION.toByte()
        result[payloadEnd + 1] = 1
        hostMac.copyInto(result, payloadEnd + 2)
        writeIcmpv6Checksum(result)
        return result
    }

    private fun writeIcmpv6Checksum(ipv6: ByteArray) {
        val payloadBytes = readU16(ipv6, IPV6_PAYLOAD_LENGTH_OFFSET)
        ipv6[IPV6_HEADER_BYTES + 2] = 0
        ipv6[IPV6_HEADER_BYTES + 3] = 0
        var sum = 0L
        fun addWords(start: Int, bytes: Int) {
            var offset = start
            val end = start + bytes
            while (offset + 1 < end) {
                sum += readU16(ipv6, offset).toLong()
                offset += 2
            }
            if (offset < end) sum += (ipv6[offset].toInt() and 0xff).toLong() shl 8
        }
        addWords(IPV6_SOURCE_OFFSET, 32)
        sum += (payloadBytes ushr 16).toLong()
        sum += (payloadBytes and 0xffff).toLong()
        sum += ICMPV6_NEXT_HEADER.toLong()
        addWords(IPV6_HEADER_BYTES, payloadBytes)
        while (sum ushr 16 != 0L) sum = (sum and 0xffff) + (sum ushr 16)
        val checksum = sum.inv().toInt() and 0xffff
        ipv6[IPV6_HEADER_BYTES + 2] = (checksum ushr 8).toByte()
        ipv6[IPV6_HEADER_BYTES + 3] = checksum.toByte()
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 8).toByte()
        target[offset + 1] = value.toByte()
    }

    private fun readU16(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 8) or (source[offset + 1].toInt() and 0xff)

    private const val IPV6_HEADER_BYTES = 40
    private const val IPV6_PAYLOAD_LENGTH_OFFSET = 4
    private const val IPV6_NEXT_HEADER_OFFSET = 6
    private const val IPV6_SOURCE_OFFSET = 8
    private const val IPV6_DESTINATION_OFFSET = 24
    private const val MAX_EXTENSION_HEADERS = 8
    private const val HOP_BY_HOP_NEXT_HEADER = 0
    private const val TCP_NEXT_HEADER = 6
    private const val UDP_NEXT_HEADER = 17
    private const val ROUTING_NEXT_HEADER = 43
    private const val FRAGMENT_NEXT_HEADER = 44
    private const val AUTHENTICATION_NEXT_HEADER = 51
    private const val DESTINATION_OPTIONS_NEXT_HEADER = 60
    private const val ICMPV6_NEXT_HEADER = 58
    private const val ICMPV6_ROUTER_SOLICITATION = 133
    private const val ICMPV6_ROUTER_ADVERTISEMENT = 134
    private const val ICMPV6_NEIGHBOR_SOLICITATION = 135
    private const val ICMPV6_NEIGHBOR_ADVERTISEMENT = 136
    private const val FRAGMENT_HEADER_BYTES = 8
    private const val FRAGMENT_OFFSET_MASK = 0xfff8
    private const val ICMPV6_NA_BYTES = 24
    private const val ICMPV6_NA_MIN_BYTES = IPV6_HEADER_BYTES + ICMPV6_NA_BYTES
    private const val ICMPV6_TARGET_LINK_LAYER_OPTION = 2
}
