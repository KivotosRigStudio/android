package io.github.kivotos.studio;
import android.os.ParcelFileDescriptor;
interface IGameFiles {
    void destroy() = 16777114;
    ParcelFileDescriptor open(String pkg, String relative) = 1;
    ParcelFileDescriptor entries(String pkg, String relative) = 2;
    long[] assetMarks(String pkg, in String[] dirs, in String[] files) = 3;
}
