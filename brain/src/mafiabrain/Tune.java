package mafiabrain;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 자동 튜닝(서버에서는 쓰지 않는다): 빠른 시뮬레이터(Sim)로 판을 많이 돌려 Brain 가중치를 고친다.
 *   목표: 투표 시간마다 공개 관점이 매긴 "마피아일 확률"의 로그 손실(낮을수록 정확). 같은 씨앗의 판들로 비교한다.
 *   방법: 지금 값에서 1~3개 가중치를 조금씩(곱으로) 바꿔 보고 좋아지면 받아들인다(언덕 오르기).
 * 실행: java -cp MafiaBrain.jar mafiabrain.Tune [판수=150] [시도=60] [결과파일=brain/tuned.txt]
 */
public final class Tune {
    static final class Res { double loss; double top; double town, mafia; int games; }

    static Res eval(int games, long seed0) {
        Res r = new Res();
        double loss = 0; int samples = 0, top = 0, topN = 0, tw = 0, mw = 0;
        for (int g = 0; g < games; g++) {
            Sim s = new Sim(seed0 + g);
            String w = s.play();
            loss += s.loss; samples += s.samples; top += s.top; topN += s.topN;
            if (w.equals("citizen")) tw++; else if (w.equals("mafia")) mw++;
        }
        r.loss = samples > 0 ? loss / samples : 9;
        r.top = topN > 0 ? (double) top / topN : 0;
        r.town = (double) tw / games; r.mafia = (double) mw / games; r.games = games;
        return r;
    }

    static String fmt(Res r) {
        return String.format("손실 %.4f, 의심 1위 적중 %.1f%%, 시민 승 %.1f%%, 마피아 승 %.1f%%", r.loss, r.top * 100, r.town * 100, r.mafia * 100);
    }

    /**
     * 마피아 모드: Sim 의 마피아 쪽 판단 값(Sim.MP)을 마피아 승률이 오르도록 고친다(추론 가중치는 그대로).
     *   실행: java -cp MafiaBrain.jar mafiabrain.Tune 200 30 결과파일 mafia
     */
    static void mafia(int games, int iters, String out) throws Exception {
        long seed = 54321;
        Random rnd = new Random(11);
        long t0 = System.currentTimeMillis();
        Res best = eval(games, seed);
        Res base = best;
        System.out.println("기본값: " + fmt(best));
        double[] cur = Sim.MP.clone();
        for (int it = 1; it <= iters; it++) {
            double[] trial = cur.clone();
            int k = 1 + rnd.nextInt(2);
            StringBuilder ch = new StringBuilder();
            for (int j = 0; j < k; j++) {
                int p = rnd.nextInt(trial.length);
                trial[p] *= Math.exp(rnd.nextGaussian() * 0.4);
                if (Sim.MPN[p].equals("swing")) trial[p] = Math.min(1, trial[p]);
                if (Sim.MPN[p].equals("vouchP")) trial[p] = Math.min(100, trial[p]);
                ch.append(Sim.MPN[p]).append(' ');
            }
            Sim.MP = trial;
            Res r = eval(games, seed);
            boolean ok = r.mafia > best.mafia;
            System.out.printf("시도 %d [%s]: %s %s%n", it, ch.toString().trim(), fmt(r), ok ? "← 채택" : "");
            if (ok) { best = r; cur = trial; } else Sim.MP = cur;
        }
        Sim.MP = Sim.MPD.clone();
        Res chkBase = eval(games, seed + 100000);
        Sim.MP = cur;
        Res chk = eval(games, seed + 100000);
        StringBuilder sb = new StringBuilder();
        sb.append("# 마피아 판단 값 자동 튜닝(").append(games).append("판 × ").append(iters).append("번 시도)\n");
        sb.append("# 기본값: ").append(fmt(base)).append("\n# 튜닝값: ").append(fmt(best)).append("\n");
        sb.append("# 확인(다른 판들) 기본값: ").append(fmt(chkBase)).append("\n# 확인(다른 판들) 튜닝값: ").append(fmt(chk)).append("\n");
        for (int i = 0; i < cur.length; i++) sb.append(i == 0 ? "" : ",").append(Sim.MPN[i]).append("=").append(cur[i]);
        sb.append("\n");
        Files.write(Paths.get(out), sb.toString().getBytes(StandardCharsets.UTF_8));
        System.out.print(sb);
        System.out.println("걸린 시간 " + (System.currentTimeMillis() - t0) / 1000 + "초");
    }

    /**
     * 난이도 비교: 같은 판들(같은 씨앗)로 시민 쪽 normal 과 hard 를 돌려 결과를 나란히 보여 준다(마피아 쪽은 normal).
     *   실행: java -cp MafiaBrain.jar mafiabrain.Tune versus [판수=300]
     */
    static void versus(int games) {
        long t0 = System.currentTimeMillis();
        Sim.townLevel = "normal";
        Res n = eval(games, 99000);
        System.out.println("시민 normal: " + fmt(n));
        Sim.townLevel = "hard";
        Res h = eval(games, 99000);
        System.out.println("시민 hard:   " + fmt(h));
        Sim.townLevel = "normal";
        System.out.println(games + "판씩, 걸린 시간 " + (System.currentTimeMillis() - t0) / 1000 + "초");
    }

    /**
     * 시민 모드: hard 시민의 판단 값(Sim.TP)과 밤 사망 패턴 무게(Brain killMix)를 시민 승률이 오르도록 고친다(마피아 쪽은 normal).
     *   실행: java -cp MafiaBrain.jar mafiabrain.Tune town [판수=200] [시도=25] [결과파일]
     */
    static void town(int games, int iters, String out) throws Exception {
        long seed = 77000;
        Random rnd = new Random(21);
        long t0 = System.currentTimeMillis();
        Sim.townLevel = "hard";
        Res best = eval(games, seed);
        Res base = best;
        System.out.println("기본값(hard): " + fmt(best));
        double[] cur = new double[Sim.TP.length + 1];
        System.arraycopy(Sim.TP, 0, cur, 0, Sim.TP.length);
        cur[Sim.TP.length] = Brain.W[Brain.KILL_MIX];
        String[] names = Arrays.copyOf(Sim.TPN, Sim.TPN.length + 1);
        names[Sim.TPN.length] = "killMix";
        for (int it = 1; it <= iters; it++) {
            double[] trial = cur.clone();
            int k = 1 + rnd.nextInt(2);
            StringBuilder ch = new StringBuilder();
            for (int j = 0; j < k; j++) {
                int p = rnd.nextInt(trial.length);
                trial[p] *= Math.exp(rnd.nextGaussian() * 0.4);
                if (names[p].equals("clashThr")) trial[p] = Math.max(0.3, Math.min(0.95, trial[p]));
                if (names[p].equals("killMix")) trial[p] = Math.min(1, trial[p]);
                ch.append(names[p]).append(' ');
            }
            System.arraycopy(trial, 0, Sim.TP, 0, Sim.TP.length);
            Brain.W[Brain.KILL_MIX] = trial[Sim.TP.length];
            Res r = eval(games, seed);
            boolean ok = r.town > best.town;
            System.out.printf("시도 %d [%s]: %s %s%n", it, ch.toString().trim(), fmt(r), ok ? "← 채택" : "");
            if (ok) { best = r; cur = trial; }
        }
        // 확인: 다른 판들에서 normal / hard 기본값 / hard 튜닝값
        Sim.townLevel = "normal";
        Res chkN = eval(games, seed + 100000);
        Sim.townLevel = "hard";
        System.arraycopy(Sim.TPD, 0, Sim.TP, 0, Sim.TP.length);
        Brain.W[Brain.KILL_MIX] = Brain.DEF[Brain.KILL_MIX];
        Res chkD = eval(games, seed + 100000);
        System.arraycopy(cur, 0, Sim.TP, 0, Sim.TP.length);
        Brain.W[Brain.KILL_MIX] = cur[Sim.TP.length];
        Res chkT = eval(games, seed + 100000);
        StringBuilder sb = new StringBuilder();
        sb.append("# hard 시민 판단 값 자동 튜닝(").append(games).append("판 × ").append(iters).append("번 시도)\n");
        sb.append("# 기본값(hard): ").append(fmt(base)).append("\n# 튜닝값(hard): ").append(fmt(best)).append("\n");
        sb.append("# 확인(다른 판들) normal: ").append(fmt(chkN)).append("\n");
        sb.append("# 확인(다른 판들) hard 기본값: ").append(fmt(chkD)).append("\n");
        sb.append("# 확인(다른 판들) hard 튜닝값: ").append(fmt(chkT)).append("\n");
        for (int i = 0; i < cur.length; i++) sb.append(i == 0 ? "" : ",").append(names[i]).append("=").append(cur[i]);
        sb.append("\n");
        Files.write(Paths.get(out), sb.toString().getBytes(StandardCharsets.UTF_8));
        System.out.print(sb);
        System.out.println("걸린 시간 " + (System.currentTimeMillis() - t0) / 1000 + "초");
    }

    public static void main(String[] a) throws Exception {
        if (a.length > 0 && a[0].equals("town")) {
            town(a.length > 1 ? Integer.parseInt(a[1]) : 200, a.length > 2 ? Integer.parseInt(a[2]) : 25, a.length > 3 ? a[3] : "brain/tuned_town.txt");
            return;
        }
        if (a.length > 0 && a[0].equals("versus")) { versus(a.length > 1 ? Integer.parseInt(a[1]) : 300); return; }
        if (a.length > 3 && a[3].equals("mafia")) { mafia(Integer.parseInt(a[0]), Integer.parseInt(a[1]), a[2]); return; }
        int games = a.length > 0 ? Integer.parseInt(a[0]) : 150;
        int iters = a.length > 1 ? Integer.parseInt(a[1]) : 60;
        String out = a.length > 2 ? a[2] : "brain/tuned.txt";
        long seed = 12345;
        Random rnd = new Random(7);
        long t0 = System.currentTimeMillis();
        Res best = eval(games, seed);
        System.out.println("기본값: " + fmt(best) + " (" + (System.currentTimeMillis() - t0) / 1000.0 + "초)");
        Res base = best;
        double[] cur = Brain.W.clone();
        for (int it = 1; it <= iters; it++) {
            double[] trial = cur.clone();
            int k = 1 + rnd.nextInt(3);
            StringBuilder ch = new StringBuilder();
            for (int j = 0; j < k; j++) {
                int p = rnd.nextInt(trial.length);
                double f = Math.exp(rnd.nextGaussian() * 0.35);
                trial[p] = trial[p] * f;
                // 확률 성격의 가중치는 1 을 넘지 않게(감싸기·지목의 마피아 쪽 무게, 지목 쪽 시민 무게는 1 을 넘을 수 있다)
                String nm = Brain.NAMES[p];
                if (!(nm.equals("cx") || nm.equals("vouchM") || nm.equals("vouchS") || nm.equals("accC"))) trial[p] = Math.min(trial[p], 0.99);
                ch.append(nm).append(' ');
            }
            Brain.W = trial;
            Res r = eval(games, seed);
            boolean ok = r.loss < best.loss;
            System.out.printf("시도 %d [%s]: %s %s%n", it, ch.toString().trim(), fmt(r), ok ? "← 채택" : "");
            if (ok) { best = r; cur = trial; } else Brain.W = cur;
        }
        Brain.W = cur;
        // 확인: 다른 씨앗에서도 나아졌는지
        Brain.W = Brain.DEF.clone();
        Res chkBase = eval(games, seed + 100000);
        Brain.W = cur;
        Res chk = eval(games, seed + 100000);
        StringBuilder sb = new StringBuilder();
        sb.append("# 자동 튜닝 결과(").append(games).append("판 × ").append(iters).append("번 시도)\n");
        sb.append("# 기본값: ").append(fmt(base)).append("\n");
        sb.append("# 튜닝값: ").append(fmt(best)).append("\n");
        sb.append("# 확인(다른 판들) 기본값: ").append(fmt(chkBase)).append("\n");
        sb.append("# 확인(다른 판들) 튜닝값: ").append(fmt(chk)).append("\n");
        sb.append(Brain.params()).append("\n");
        Files.write(Paths.get(out), sb.toString().getBytes(StandardCharsets.UTF_8));
        System.out.print(sb);
        System.out.println("걸린 시간 " + (System.currentTimeMillis() - t0) / 1000 + "초");
    }
}
