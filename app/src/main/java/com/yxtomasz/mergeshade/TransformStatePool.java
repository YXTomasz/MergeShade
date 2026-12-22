package com.yxtomasz.mergeshade;

/**
 * android.util.Pools.SimplePool 的最小等价实现（Pools 是 @hide，公共 SDK 不可编译）。
 * 语义与原生一致：acquire() 空池返回 null；release() 超过容量则丢弃。
 */
final class TransformStatePool<T> {
    private final Object[] mPool;
    private int mPoolSize;

    TransformStatePool(int maxPoolSize) {
        mPool = new Object[Math.max(1, maxPoolSize)];
    }

    @SuppressWarnings("unchecked")
    T acquire() {
        if (mPoolSize > 0) {
            int index = --mPoolSize;
            T instance = (T) mPool[index];
            mPool[index] = null;
            return instance;
        }
        return null;
    }

    void release(T instance) {
        if (mPoolSize < mPool.length) {
            mPool[mPoolSize++] = instance;
        }
    }
}
