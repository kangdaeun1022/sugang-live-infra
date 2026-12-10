package sugang;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 참가자 행에 FOR UPDATE를 건 이유(ADR 002-1)를 InnoDB 동작만 떼어서 확인한다.
 * 규칙은 "부모 하나에 자식은 1개까지". 학점 검사처럼 "내 목록을 읽고 판단한 뒤 넣는" 모양이다.
 * MySQL 기본 격리 수준 REPEATABLE READ 기준.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class InnoDbReadBehaviorTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        jdbc.sql("CREATE TABLE IF NOT EXISTS demo_parent (id INT PRIMARY KEY)").update();
        jdbc.sql("CREATE TABLE IF NOT EXISTS demo_child (id INT PRIMARY KEY AUTO_INCREMENT, parent_id INT NOT NULL)").update();
        jdbc.sql("DELETE FROM demo_child").update();
        jdbc.sql("DELETE FROM demo_parent").update();
        jdbc.sql("INSERT INTO demo_parent VALUES (1)").update();
    }

    @Test
    void 일반_SELECT는_트랜잭션의_첫_읽기_시점_스냅샷을_계속_본다() throws Exception {
        CountDownLatch snapshotTaken = new CountDownLatch(1);
        CountDownLatch otherCommitted = new CountDownLatch(1);
        List<Integer> seen = new CopyOnWriteArrayList<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();

        Future<?> reader = pool.submit(() -> transaction.executeWithoutResult(s -> {
            seen.add(children());                  // 여기서 스냅샷이 생긴다
            snapshotTaken.countDown();
            await(otherCommitted);
            seen.add(children());                  // 다른 트랜잭션이 커밋했어도 안 보인다
            seen.add(jdbc.sql("SELECT COUNT(*) FROM demo_child WHERE parent_id = 1 FOR UPDATE")
                    .query(Integer.class).single()); // 잠금 읽기는 최신 커밋을 읽는다
        }));

        await(snapshotTaken);
        insertChild();                             // 자동 커밋
        otherCommitted.countDown();
        reader.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(seen).containsExactly(0, 0, 1);
    }

    @Test
    void 잠금_없이_읽고_판단하면_동시에_들어온_둘_다_통과한다() throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);

        runTwice(() -> transaction.executeWithoutResult(s -> {
            int count = children();
            await(bothRead);                       // 둘 다 0개를 본 뒤에 넣게 만든다
            if (count < 1) {
                insertChild();
            }
        }));

        assertThat(children()).isEqualTo(2);       // 규칙이 깨진다. 7과목이 21학점까지 들어간 것과 같은 모양
    }

    @Test
    void 부모_행을_먼저_잠그면_뒤_트랜잭션은_기다렸다가_최신_목록으로_판단한다() throws Exception {
        runTwice(() -> transaction.executeWithoutResult(s -> {
            lockParent();                          // 뒤에 온 쪽은 여기서 앞 트랜잭션 커밋까지 기다린다
            if (children() < 1) {                  // 스냅샷이 잠금을 얻은 뒤에 생기므로 앞의 INSERT가 보인다
                insertChild();
            }
        }));

        assertThat(children()).isEqualTo(1);
    }

    @Test
    void 잠그기_전에_일반_SELECT를_먼저_하면_잠금을_얻어도_옛_스냅샷으로_판단한다() throws Exception {
        CountDownLatch firstHoldsLock = new CountDownLatch(1);
        CountDownLatch secondTookSnapshot = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Future<?> first = pool.submit(() -> transaction.executeWithoutResult(s -> {
            lockParent();
            if (children() < 1) {
                insertChild();
            }
            firstHoldsLock.countDown();
            await(secondTookSnapshot);
            sleep(300);                            // 두 번째가 잠금 대기에 들어갈 시간을 준다
        }));
        Future<?> second = pool.submit(() -> transaction.executeWithoutResult(s -> {
            await(firstHoldsLock);
            jdbc.sql("SELECT COUNT(*) FROM demo_parent").query(Integer.class).single(); // 스냅샷이 여기서 생긴다
            secondTookSnapshot.countDown();
            lockParent();                          // 첫 번째 커밋까지 기다린다
            if (children() < 1) {                  // 하지만 스냅샷은 커밋 전 것이라 0개로 보인다
                insertChild();
            }
        }));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        // 그래서 LiveService.apply, PracticeService.apply 모두 트랜잭션 첫 문장이 잠금 읽기다.
        assertThat(children()).isEqualTo(2);
    }

    private int children() {
        return jdbc.sql("SELECT COUNT(*) FROM demo_child WHERE parent_id = 1").query(Integer.class).single();
    }

    private void insertChild() {
        jdbc.sql("INSERT INTO demo_child (parent_id) VALUES (1)").update();
    }

    private void lockParent() {
        jdbc.sql("SELECT id FROM demo_parent WHERE id = 1 FOR UPDATE").query(Integer.class).single();
    }

    private static void runTwice(Runnable work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> a = pool.submit(work);
        Future<?> b = pool.submit(work);
        a.get(10, TimeUnit.SECONDS);
        b.get(10, TimeUnit.SECONDS);
        pool.shutdown();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
