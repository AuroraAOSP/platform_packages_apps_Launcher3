// SPDX-License-Identifier: Apache-2.0
package com.aurora.prism.launcher.host

import android.os.Parcel
import android.os.Parcelable

data class PrismWidgetInfo(
    val providerPackage: String,
    val providerClass: String,
    val label: String,
    val userId: Int = 0,
    val minWidthDp: Int = 110,
    val minHeightDp: Int = 110,
    val targetCellWidth: Int = 2,
    val targetCellHeight: Int = 2,
) : Parcelable {
    constructor(parcel: Parcel) : this(
        providerPackage = parcel.readString().orEmpty(),
        providerClass = parcel.readString().orEmpty(),
        label = parcel.readString().orEmpty(),
        userId = parcel.readInt(),
        minWidthDp = parcel.readInt(),
        minHeightDp = parcel.readInt(),
        targetCellWidth = parcel.readInt(),
        targetCellHeight = parcel.readInt(),
    )

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(providerPackage)
        dest.writeString(providerClass)
        dest.writeString(label)
        dest.writeInt(userId)
        dest.writeInt(minWidthDp)
        dest.writeInt(minHeightDp)
        dest.writeInt(targetCellWidth)
        dest.writeInt(targetCellHeight)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<PrismWidgetInfo> {
        override fun createFromParcel(source: Parcel): PrismWidgetInfo = PrismWidgetInfo(source)
        override fun newArray(size: Int): Array<PrismWidgetInfo?> = arrayOfNulls(size)
    }
}
