package marauroa.server.db.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import marauroa.server.db.DBTransaction;
import marauroa.server.db.TransactionPool;

public class DBCommandQueueTest {
	private Field queueInstance;
	private Field poolInstance;
	private Object previousQueue;
	private TransactionPool previousPool;
	private DBCommandQueue queue;
	private ControllablePool pool;
	private CountDownLatch blocker;

	@Before
	public void setUp() throws Exception {
		queueInstance = DBCommandQueue.class.getDeclaredField("instance");
		queueInstance.setAccessible(true);
		previousQueue = queueInstance.get(null);
		queueInstance.set(null, null);
		poolInstance = TransactionPool.class.getDeclaredField("dbtransactionPool");
		poolInstance.setAccessible(true);
		previousPool = (TransactionPool) poolInstance.get(null);
		poolInstance.set(null, null);
		pool = new ControllablePool();
		pool.registerGlobally();
		queue = DBCommandQueue.get();
		blocker = new CountDownLatch(1);
	}

	@After
	public void tearDown() throws Exception {
		blocker.countDown();
		queue.finish();
		poolInstance.set(null, previousPool);
		queueInstance.set(null, previousQueue);
	}

	@Test(timeout = 15000)
	public void finishWaitsForPendingCommandsBeforeReturning() throws Exception {
		CountDownLatch firstStarted = new CountDownLatch(1);
		AtomicInteger completed = new AtomicInteger();
		queue.enqueue(new ControlledCommand(() -> {
			firstStarted.countDown();
			try {
				if (!blocker.await(10, TimeUnit.SECONDS)) {
					throw new AssertionError("Timed out waiting for test release");
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
			completed.incrementAndGet();
		}));
		assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
		queue.enqueue(new ControlledCommand(completed::incrementAndGet));

		Thread finishing = new Thread(queue::finish, "test-shutdown");
		finishing.start();
		try {
			finishing.join(250);
			assertTrue("finish must wait for the pending commands", finishing.isAlive());
		} finally {
			blocker.countDown();
			finishing.join(10000);
		}
		assertFalse(finishing.isAlive());
		assertEquals(2, completed.get());
		queue.finish();
		assertEquals("Pool must close after queued work, once", 1, pool.closeCount);
	}

	@Test(timeout = 15000)
	public void finishCanBeCalledFromWorkerWithoutDeadlock() throws Exception {
		CountDownLatch called = new CountDownLatch(1);
		AtomicInteger completed = new AtomicInteger();
		queue.enqueue(new ControlledCommand(() -> {
			DBCommandQueue.get().finish();
			completed.incrementAndGet();
			called.countDown();
		}));
		assertTrue(called.await(10, TimeUnit.SECONDS));
		queue.finish();
		assertEquals(1, completed.get());
	}

	private static class ControllablePool extends TransactionPool {
		private int closeCount;

		ControllablePool() {
			super(new Properties());
		}

		@Override
		public void close() {
			closeCount++;
			super.close();
		}

		@Override
		public DBTransaction beginWork() {
			return null;
		}

		@Override
		public void commit(DBTransaction transaction) {
			// No SQL is needed to exercise queue lifecycle behavior.
		}

		@Override
		public void rollback(DBTransaction transaction) {
			// No SQL is needed to exercise queue lifecycle behavior.
		}
	}

	private static class ControlledCommand implements DBCommand {
		private final Runnable action;
		private Exception exception;
		private Timestamp enqueueTime;

		ControlledCommand(Runnable action) {
			this.action = action;
		}

		@Override
		public void execute(DBTransaction transaction) {
			action.run();
		}

		@Override
		public Exception getException() {
			return exception;
		}

		@Override
		public void setException(Exception exception) {
			this.exception = exception;
		}

		@Override
		public Timestamp getEnqueueTime() {
			return enqueueTime;
		}

		@Override
		public void setEnqueueTime(Timestamp enqueueTime) {
			this.enqueueTime = enqueueTime;
		}
	}
}
