// SPDX-License-Identifier: Apache-2.0
package com.aurora.prism.launcher.host

import android.os.Parcel
import android.os.Parcelable

data class PrismAppInfo(
    val packageName: String,
    val className: String,
    val label: String,
    val userId: Int = 0,
    val badgeCount: Int = 0,
    val isSystem: Boolean = false,
) : Parcelable {
    constructor(parcel: Parcel) : this(
        packageName = parcel.readString().orEmpty(),
        className = parcel.readString().orEmpty(),
        label = parcel.readString().orEmpty(),
        userId = parcel.readInt(),
        badgeCount = parcel.readInt(),
        isSystem = parcel.readInt() != 0,
    )

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(packageName)
        dest.writeString(className)
        dest.writeString(label)
        dest.writeInt(userId)
        dest.writeInt(badgeCount)
        dest.writeInt(if (isSystem) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<PrismAppInfo> {
        override fun createFromParcel(source: Parcel): PrismAppInfo = PrismAppInfo(source)
        override fun newArray(size: Int): Array<PrismAppInfo?> = arrayOfNulls(size)
    }
}
