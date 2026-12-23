package com.example.labelscan

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * 记录列表适配器
 */
class RecordAdapter(private val records: List<Pair<String, String>>) : RecyclerView.Adapter<RecordAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvModel: TextView = view.findViewById(R.id.tv_item_model)
        val tvSerial: TextView = view.findViewById(R.id.tv_item_serial)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(android.R.layout.simple_list_item_2, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val (model, serial) = records[position]
        holder.tvModel.text = model
        holder.tvSerial.text = serial
    }

    override fun getItemCount() = records.size
}
