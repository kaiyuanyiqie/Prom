package org.freeway.share.core

import io.nekohasekai.libbox.Int32Iterator
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface

/** List-backed iterators for the libbox Java API. */
class StringListIterator(private val items: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < items.size
    override fun next(): String = items[index++]
    override fun len(): Int = items.size
}

class Int32ListIterator(private val items: List<Int>) : Int32Iterator {
    private var index = 0
    override fun hasNext(): Boolean = index < items.size
    override fun next(): Int = items[index++]
    override fun len(): Int = items.size
}

class NetworkInterfaceListIterator(
    private val items: List<BoxNetworkInterface>
) : NetworkInterfaceIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < items.size
    override fun next(): BoxNetworkInterface = items[index++]
}
