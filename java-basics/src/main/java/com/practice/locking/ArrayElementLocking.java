/*
package com.practice.locking;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public class ArrayElementLocking {

    public static void main(String[] args) {

        ArrayElementLocking obj = new ArrayElementLocking();

        int[] arr = {1, 2, 3, 4, 5};

        obj.lockArrayElement(arr);

    }

    private Lock lock = new ReentrantLock();

    private void lockArrayElement(int[] arr) {

        for (int i = 0; i < arr.length; i++) {
            lock.lock();
            arr[i] = arr[i] * 10;
            lock.unlock();
        }

    }
}
*/
