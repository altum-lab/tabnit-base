package com.altumlab.tabnit.api;

import com.altumlab.tabnit.connect.CollectionRun;
import com.altumlab.tabnit.connect.Source;
import com.altumlab.tabnit.connect.Sources;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * 예약한 때가 된 소스의 수집을 돌린다 (카드 C-26, D7 "수집의 예약과 증분", D2 AD-499).
 *
 * <p>일꾼 하나가 정한 주기 (설치 설정 tabnit.sources.schedule-tick)마다 서버의 시계를 읽어 {@link #runDue(Instant)} 를
 * 부른다. 어느 소스가 돌 때인지는 저장된 것 (예약의 간격, 예약이 돌린 마지막 수집의 때)과 받은 때만으로 정한다: 일꾼이 언제
 * 깨어났는지에 따르지 않는다. 그래서 서버가 꺼져 있어 놓친 때는 다시 뜬 뒤 한 번만 돈다.
 */
class SourceCollectionScheduler implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(SourceCollectionScheduler.class);

	private final Sources sources;

	private final SourceCollectionRuns runs;

	private final Clock clock;

	/** 예약을 보는 주기. 0 이면 일꾼을 띄우지 않는다 (예약이 돌지 않는다). */
	private final Duration tick;

	/** 내려갈 때 돌고 있는 수집을 기다리는 한도. */
	private static final Duration STOP_WAIT = Duration.ofSeconds(30);

	private ScheduledExecutorService worker;

	/** 설치의 시간대. 매시, 매일, 매주의 예약의 때는 이 시간대의 것이다 (카드 C-36, D2 AD-561). */
	private final java.time.ZoneId zone;

	SourceCollectionScheduler(Sources sources, SourceCollectionRuns runs, Clock clock, Duration tick, java.time.ZoneId zone) {
		this.zone = java.util.Objects.requireNonNull(zone, "설치의 시간대는 반드시 있어야 합니다");
		if (tick.isNegative() || (!tick.isZero() && tick.toMillis() < 1)) {
			throw new IllegalStateException("설치 설정 tabnit.sources.schedule-tick 이 틀렸습니다. 0 (예약을 돌리지 않는다)이나"
					+ " 1밀리초 이상의 시간 (예: 30s)을 적으세요.");
		}
		this.sources = sources;
		this.runs = runs;
		this.clock = clock;
		this.tick = tick;
	}

	/**
	 * 그 때에 예약한 수집을 돌릴 소스를 식별자의 차례로 하나씩 돌린다. 하나가 실패해도 다음 소스는 돈다.
	 *
	 * @param now 지금. 일꾼은 서버의 시계에서 읽어 주고, 시험은 정한 때를 준다
	 * @return 돌린 수집의 기록. 돌릴 것이 없으면 비어 있다
	 */
	List<CollectionRun> runDue(Instant now) {
		List<CollectionRun> done = new ArrayList<>();
		for (Source source : this.sources.due(now, this.zone)) {
			try {
				done.add(this.runs.scheduled(source, now));
			}
			catch (RuntimeException e) {
				// 감사 기록이나 이력을 남기지 못했다. 삼키지 않는다: 기록에 남기고 다음 소스로 간다. 다음 주기에 다시 본다.
				log.error("소스 {} 의 예약 수집을 돌리지 못했습니다", source.id(), e);
			}
		}
		return done;
	}

	@Override
	public synchronized void start() {
		if (this.tick.isZero() || this.worker != null) {
			return;
		}
		this.worker = Executors.newSingleThreadScheduledExecutor(task -> {
			Thread thread = new Thread(task, "tabnit-collection-scheduler");
			thread.setDaemon(true);
			return thread;
		});
		// 앞의 것이 끝난 뒤부터 주기를 센다: 수집이 오래 걸려도 겹쳐 돌지 않는다.
		this.worker.scheduleWithFixedDelay(this::tick, this.tick.toMillis(), this.tick.toMillis(), TimeUnit.MILLISECONDS);
	}

	/** 복원이 멈추고 기다리는 것. 없으면 (시험) 멈추지 않는다. */
	private volatile ApiActivity activity;

	void pausedBy(ApiActivity activity) {
		this.activity = activity;
	}

	private void tick() {
		try {
			// 예약이 하나도 없으면 시계를 읽지 않는다: 예약을 쓰지 않는 설치에서 이 일꾼은 아무것에도 닿지 않는다.
			if (this.sources.anyScheduled()) {
				// 복원하는 중이면 이 주기를 건너뛴다. 도는 동안은 돌고 있는 일로 센다: 복원이 끝나기를 기다린다 (D2 AD-589).
				if (this.activity != null && !this.activity.tryEnter()) {
					return;
				}
				try {
					runDue(this.clock.instant());
				}
				finally {
					if (this.activity != null) {
						this.activity.leave();
					}
				}
			}
		}
		catch (Throwable e) {
			// 예약한 소스를 읽지 못했거나 (저장소에 닿지 못했다) 수집이 오류로 끝났다 (메모리가 모자란 것도 여기로 온다).
			// 일꾼을 멈추지 않는다: 여기서 나가면 뒤의 주기가 모두 끊긴다. 기록에 남기고 다음 주기에 다시 본다.
			log.error("예약한 수집을 보지 못했습니다", e);
		}
	}

	@Override
	public synchronized void stop() {
		if (this.worker != null) {
			// 새 주기를 받지 않고, 돌고 있는 수집이 판과 이력을 다 남기기를 기다린다. 한도를 넘으면 끊는다.
			this.worker.shutdown();
			try {
				if (!this.worker.awaitTermination(STOP_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
					log.warn("돌고 있는 예약 수집이 {}초 안에 끝나지 않아 끊습니다", STOP_WAIT.toSeconds());
					this.worker.shutdownNow();
				}
			}
			catch (InterruptedException e) {
				this.worker.shutdownNow();
				Thread.currentThread().interrupt();
			}
			this.worker = null;
		}
	}

	@Override
	public synchronized boolean isRunning() {
		return this.worker != null;
	}
}
