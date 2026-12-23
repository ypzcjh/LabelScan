package com.example.labelscan

/**
 * 内存中的记录存储。暂不持久化，导出或分享时才生成文件。
 */
class RecordStore {
    val records = mutableListOf<Pair<String, String>>()

    fun add(model: String, serial: String) {
        records.add(Pair(model, serial))
    }

    fun removeLast() {
        if (records.isNotEmpty()) records.removeAt(records.size - 1)
    }

    fun clear() {
        records.clear()
    }
}
