package com.schooldashboard.integration;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;

/**
 * Bounds the caller's wait and aborts the HTTP exchange, including its response
 * body.
 */
public final class CalendarFetchExecutor implements AutoCloseable {

	private final ThreadPoolExecutor executor;

	public CalendarFetchExecutor(String threadName) {
		this(new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), runnable -> {
			Thread thread = new Thread(runnable, threadName);
			thread.setDaemon(true);
			return thread;
		}));
	}

	CalendarFetchExecutor(ThreadPoolExecutor executor) {
		this.executor = executor;
	}

	public <T> T execute(HttpUriRequestBase request, Callable<T> operation, Duration timeout)
			throws InterruptedException, ExecutionException, TimeoutException {
		FutureTask<T> task = new FutureTask<>(operation);
		executor.execute(task);
		try {
			return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		} catch (InterruptedException | TimeoutException e) {
			request.cancel();
			task.cancel(true);
			executor.remove(task);
			throw e;
		}
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}
}
