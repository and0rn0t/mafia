package mafiabrain;

import java.util.*;

/**
 * 자동 튜닝용 빠른 게임 시뮬레이터(서버에서는 쓰지 않는다). ROLES.md 규칙을 줄여서 옮기고, 봇 판단은 mtest.sk 를 줄여서 옮겼다.
 * 추론은 서버와 같은 Brain 을 쓴다(그래서 Brain 의 가중치를 바꾸면 봇 행동과 추론 정확도가 함께 바뀐다).
 *
 * 줄인 것: 직업 구성은 12인 기준(마피아 2, 보조 1, 중립 1, 시민 8: 경찰·의사·광인 + 무작위 5).
 *   보조(스파이·마녀·마담)는 능력 효과 없이 밤에 대상만 고른다(탐정에게 보임). 중립은 암살자 또는 광대.
 *   주술사·건달·수호자·자경단·기자·정치인·테러리스트·군인은 핵심 효과만(무효화는 없음). 말은 하지 않고 말이 남기는 사실만 남긴다.
 */
final class Sim {
    static final int M = Brain.M, S = Brain.S, N = Brain.N, C = Brain.C;
    static final String[] OPT = {"detective", "soldier", "reporter", "politician", "guardian", "vigilante", "terrorist", "shaman", "thug"};
    static final Set<String> ACTING = new HashSet<>(Arrays.asList("police", "doctor", "detective", "guardian", "shaman", "thug"));

    // 마피아 쪽 판단 값(자동 튜닝 대상, Tune 의 mafia 모드). mtest.sk 의 같은 상수와 맞춘다
    static final String[] MPN = {"ccThr", "riskW", "frameW", "keepSus", "fpThr", "pileW", "pileEnd", "pfW", "docDodge", "swing", "vouchP"};
    static final double[] MPD = {0.03, 400, 150, 70, 0.05, 12, 42, 0.6, 60, 1.0, 30};
    static double[] MP = MPD.clone();
    // 난이도(mtest.sk mBotLevel 과 같게): 시민 쪽 "hard" 면 추론에 고수 관점(Brain.hardFactor)을 쓰고 직업이 겹친 둘을 섣불리 처형하지 않는다
    static String townLevel = "normal";
    // hard 시민의 판단 값(자동 튜닝 대상, Tune 의 town 모드). normal 은 TPD 그대로(mtest.sk 와 같다)
    static final String[] TPN = {"clashPen", "clashThr", "keyDisc", "follow", "stance"};
    static final double[] TPD = {80, 0.6, 0.7, 12, 40};
    static double[] TP = TPD.clone();
    static double tp(int i) { return "hard".equals(townLevel) ? TP[i] : TPD[i]; }

    final Random rnd;
    int n = 12;
    String[] id, role, fake, claim, fakeRole;
    int[] type, dd;
    boolean[] alive, nd, late, liarF;
    int[] pub; // 공개된 직업의 종류(-1 없음)
    String[] pubRole;
    Map<Integer, String>[] rep;           // 날 → "직업|대상|결과"
    List<String> pol = new ArrayList<>(), pv = new ArrayList<>(), acc = new ArrayList<>(), vouch = new ArrayList<>();
    Map<String, String>[] know;           // 봇이 아는 것: 대상 id → M/T
    int day = 0;
    boolean soldierHit, reporterUsed, vigUsed;
    String winner = "";
    int[] act;                            // 이번 밤 능력 대상(-1 없음)
    int thugBlock = -1;
    boolean[] fpAcc;
    int[] frameT;
    String[] stance;
    // 측정
    double loss; int samples, top, topN;

    @SuppressWarnings("unchecked")
    Sim(long seed) {
        rnd = new Random(seed);
        id = new String[n]; role = new String[n]; fake = new String[n]; claim = new String[n]; fakeRole = new String[n];
        type = new int[n]; dd = new int[n]; alive = new boolean[n]; nd = new boolean[n]; late = new boolean[n]; liarF = new boolean[n];
        pub = new int[n]; pubRole = new String[n]; rep = new Map[n]; know = new Map[n]; act = new int[n];
        fpAcc = new boolean[n]; frameT = new int[n]; stance = new String[n];
        List<String> roles = new ArrayList<>(Arrays.asList("mafia", "mafia"));
        String[] sup = {"spy", "witch", "madam"};
        roles.add(sup[rnd.nextInt(3)]);
        roles.add(rnd.nextInt(10) < 7 ? "assassin" : "jester");
        roles.add("police"); roles.add("doctor"); roles.add("madman");
        List<String> opt = new ArrayList<>(Arrays.asList(OPT));
        Collections.shuffle(opt, rnd);
        for (int i = 0; i < 5; i++) roles.add(opt.get(i));
        Collections.shuffle(roles, rnd);
        String[] fakes = {"police", "doctor", "detective", "guardian", "shaman", "reporter", "soldier", "terrorist"};
        for (int i = 0; i < n; i++) {
            id[i] = "p" + i; role[i] = roles.get(i); alive[i] = true; pub[i] = -1; rep[i] = new HashMap<>(); know[i] = new HashMap<>(); frameT[i] = -1;
            String r = role[i];
            type[i] = r.equals("mafia") ? M : (r.equals("spy") || r.equals("witch") || r.equals("madam")) ? S : (r.equals("assassin") || r.equals("jester")) ? N : C;
            if (r.equals("madman")) fake[i] = fakes[rnd.nextInt(fakes.length)];
        }
    }

    String actRole(int i) { return role[i].equals("madman") ? fake[i] : role[i]; }
    boolean liar(int i) { return type[i] != C; }
    // 마피아 봇이 아는 팀원: 마피아끼리(보조는 접선 전이라 모른다고 본다)
    boolean knowsMate(int b, int t) { return b != t && type[b] == M && type[t] == M; }

    List<Integer> aliveList() { List<Integer> l = new ArrayList<>(); for (int i = 0; i < n; i++) if (alive[i]) l.add(i); return l; }
    String aliveCsv() { StringBuilder sb = new StringBuilder(); for (int i : aliveList()) sb.append(sb.length() == 0 ? "" : ",").append(id[i]); return sb.toString(); }

    String facts() {
        StringBuilder s = new StringBuilder("comp|2|1|1;mad|1");
        for (int i = 0; i < n; i++) s.append(";p|").append(id[i]);
        for (int i = 0; i < n; i++) {
            if (claim[i] != null) s.append(";cl|").append(id[i]).append('|').append(claim[i]);
            if (pub[i] >= 0) s.append(";pub|").append(id[i]).append('|').append("MSNC".charAt(pub[i]));
            if (nd[i]) s.append(";nd|").append(id[i]);
            if (dd[i] > 0) s.append(";dd|").append(id[i]).append('|').append(dd[i]);
            if (late[i]) s.append(";late|").append(id[i]);
            if (liarF[i]) s.append(";liar|").append(id[i]);
            for (Map.Entry<Integer, String> e : rep[i].entrySet()) s.append(";rp|").append(id[i]).append('|').append(e.getKey()).append('|').append(e.getValue());
        }
        for (String x : pol) s.append(";pol|").append(x);
        for (String x : pv) s.append(";pv|").append(x);
        for (String x : acc) s.append(";acc|").append(x);
        for (String x : vouch) s.append(";vouch|").append(x);
        s.append(";al|").append(aliveCsv());
        return s.toString();
    }

    void load() { Brain.load(facts()); Brain.view("", "", ""); }

    String cons(int b) {
        StringBuilder s = new StringBuilder("me|C;role|").append(actRole(b));
        if ("hard".equals(townLevel)) s.append(";hard|1");
        for (Map.Entry<String, String> e : know[b].entrySet()) s.append(";k|").append(e.getKey()).append('|').append(e.getValue());
        return s.toString();
    }

    void view(int b) { Brain.view(id[b], id[b], cons(b)); }

    double pm(String key, int t) { double v = Brain.pm(key, id[t]); return v < 0 ? 0.17 : v; }
    double pe(String key, int t) { return pm(key, t) + Math.max(0, Brain.ps(key, id[t])) + Math.max(0, Brain.pn(key, id[t])); }
    double wm(String key, int t) { return pm(key, t) * 350 + (Math.max(0, Brain.ps(key, id[t])) + Math.max(0, Brain.pn(key, id[t]))) * 140 - 60; }

    String shown(int t) { return pubRole[t] != null ? pubRole[t] : claim[t]; }

    double roleValue(int t) {
        String c = shown(t);
        double v = 20;
        if (c == null) v = 25;
        else switch (c) {
            case "police": v = 110; break; case "detective": v = 90; break; case "doctor": v = 75; break; case "guardian": v = 55; break;
            case "shaman": case "reporter": v = 45; break; case "vigilante": v = 40; break; case "soldier": v = 5; break; default: v = 20;
        }
        if (pub[t] == C) v += 30;
        return v;
    }

    double protect(int b, int t) {
        double pc = t == b || "T".equals(know[b].get(id[t])) ? 1 : 1 - pe(id[b], t);
        return roleValue(t) * pc;
    }

    // ---- 밤
    void night() {
        Arrays.fill(act, -1);
        load();
        List<Integer> al = aliveList();
        for (int b : al) if (!liar(b)) view(b);
        int leader = -1;
        for (int b : al) if (type[b] == M) { leader = b; break; }
        int heal = -1, guard = -1, guardian = -1, killM = -1, killA = -1, vig = -1, vigT = -1;
        for (int b : al) {
            String r = actRole(b);
            switch (role[b]) {
                case "mafia":
                    if (b == leader) { killM = mafiaPick(b); act[b] = killM; }
                    break;
                case "spy": case "witch":
                    act[b] = randomOther(b);
                    break;
                case "assassin":
                    killA = bestThreat(b); act[b] = killA;
                    break;
                default: break;
            }
            if (type[b] != C) continue;
            switch (r) {
                case "doctor":
                    heal = rnd.nextInt(100) < 35 ? b : argmax(b, t -> protect(b, t), false);
                    if (!role[b].equals("madman")) act[b] = heal; else { act[b] = heal; heal = -1; }
                    break;
                case "guardian":
                    int g = argmax(b, t -> protect(b, t), true);
                    act[b] = g;
                    if (!role[b].equals("madman")) { guard = g; guardian = b; }
                    break;
                case "police": case "detective":
                    act[b] = probePick(b, r.equals("police") ? "M" : "C");
                    break;
                case "shaman": case "thug":
                    act[b] = argmax(b, t -> wm(id[b], t), true);
                    break;
                case "vigilante":
                    if (!vigUsed && !role[b].equals("madman")) {
                        int t = argmax(b, x -> pm(id[b], x), true);
                        if (t >= 0 && pm(id[b], t) > 0.7) { vig = b; vigT = t; act[b] = t; }
                    }
                    break;
                case "reporter":
                    if (day >= 2 && !reporterUsed && !role[b].equals("madman")) {
                        int t = argmax(b, x -> wm(id[b], x), true);
                        act[b] = t;
                    }
                    break;
                default: break;
            }
        }
        // 처리
        Set<Integer> dead = new LinkedHashSet<>();
        if (vig >= 0) { vigUsed = true; dead.add(vigT); if (type[vigT] == C) dead.add(vig); }
        if (killA >= 0 && killA != heal) {
            if (killA == guard && guardian >= 0) dead.add(guardian); else dead.add(killA);
        }
        if (killM >= 0 && killM != heal) {
            if (killM == guard && guardian >= 0) dead.add(guardian);
            else if (role[killM].equals("soldier") && !soldierHit) { soldierHit = true; pub[killM] = C; pubRole[killM] = "soldier"; }
            else dead.add(killM);
        }
        thugBlock = -1;
        for (int b : al) if (role[b].equals("thug") && act[b] >= 0) thugBlock = act[b];
        day++;
        for (int d : dead) { alive[d] = false; nd[d] = true; dd[d] = day; }
        // 기자 공개
        for (int b : al) {
            if (role[b].equals("reporter") && act[b] >= 0 && alive[b]) { reporterUsed = true; int t = act[b]; pub[t] = type[t]; pubRole[t] = role[t]; }
        }
        // 경찰 결과
        for (int b : al) {
            if (role[b].equals("police") && act[b] >= 0) know[b].put(id[act[b]], role[act[b]].equals("mafia") ? "M" : "T");
        }
        healed = heal; killedM = killM;
    }

    int healed = -1, killedM = -1;

    interface Score { double f(int t); }

    int argmax(int b, Score sc, boolean notSelf) {
        int best = -1; double bs = -1e18;
        for (int t : aliveList()) {
            if (notSelf && t == b) continue;
            double v = sc.f(t) + rnd.nextDouble() * 4;
            if (v > bs) { bs = v; best = t; }
        }
        return best;
    }

    int randomOther(int b) {
        List<Integer> l = aliveList(); l.remove((Integer) b);
        return l.isEmpty() ? -1 : l.get(rnd.nextInt(l.size()));
    }

    int probePick(int b, String kind) {
        String cs = cons(b), al = aliveCsv();
        int best = -1; double bs = 0.01;
        for (int t : aliveList()) {
            if (t == b || know[b].containsKey(id[t]) || pub[t] >= 0) continue;
            double g = Brain.probe(id[b], cs, al, id[t], kind) + rnd.nextDouble() * 0.02;
            if (g > bs) { bs = g; best = t; }
        }
        return best >= 0 ? best : randomOther(b);
    }

    String mates(int b) {
        StringBuilder s = new StringBuilder(id[b]);
        for (int t : aliveList()) if (knowsMate(b, t)) s.append(',').append(id[t]);
        return s.toString();
    }

    double threatBase(int b, int t) {
        String c = shown(t);
        double s = 0;
        if (c == null) return 15;
        switch (c) {
            case "police": s = 110 + (pub[t] == C ? 50 : 0); break; case "detective": s = 90; break; case "doctor": s = 75; break;
            case "guardian": s = 60; break; case "shaman": case "reporter": s = 45; break; case "vigilante": s = 40; break; case "thug": s = 20; break;
            case "soldier": s = role[b].equals("assassin") || pub[t] == C ? 0 : -80; break; default: s = 5;
        }
        return s;
    }

    int mafiaPick(int b) {
        String ms = mates(b), al = aliveCsv();
        // 의사가 지킬 것 같은 사람(공개 관점에서 지킬 가치가 가장 큰 사람)은 피한다
        int dodge = -1; double dv = -1;
        for (int t : aliveList()) { if (t == b) continue; double v = roleValue(t) * (1 - pe("", t)); if (v > dv) { dv = v; dodge = t; } }
        double r0 = Brain.risk("", ms);
        int best = -1; double bs = -1e18;
        for (int t : aliveList()) {
            if (t == b || knowsMate(b, t)) continue;
            double s = threatBase(b, t) + rnd.nextDouble() * 8;
            double r1 = Brain.risk("nd|" + id[t], ms);
            if (r0 >= 0 && r1 >= 0) s -= (r1 - r0) * MP[1];
            String fr = Brain.frame("nd|" + id[t], ms, al);
            if (!fr.isEmpty()) s += Double.parseDouble(fr.split("\\|")[0]) * MP[2];
            if (wm("", t) >= 60) s -= MP[3];
            if (t == dodge) s -= MP[8];
            if (s > bs) { bs = s; best = t; }
        }
        return best;
    }

    int bestThreat(int b) {
        int best = -1; double bs = -1e18;
        for (int t : aliveList()) { if (t == b) continue; double s = threatBase(b, t) + rnd.nextDouble() * 8; if (s > bs) { bs = s; best = t; } }
        return best;
    }

    // ---- 아침 보고
    void reports() {
        boolean counterDone = false;
        for (int i = 0; i < n; i++) {
            if (!alive[i]) continue;
            String spec;
            if (!liar(i)) spec = truthSpec(i);
            else {
                if (pub[i] >= 0) continue;
                // 거짓말하는 쪽만 미리 따져 보므로 그때만 지금까지의 보고로 다시 계산한다
                load();
                spec = null;
                // 맞경: 앞서 보고한 경찰 주장자가 나나 팀원을 마피아로 지목
                if (!counterDone && (claim[i] == null || "police".equals(claim[i]))) {
                    for (int p = 0; p < i && spec == null; p++) {
                        String ps = rep[p].get(day);
                        if (ps == null || !alive[p] || !ps.startsWith("police|") || !ps.endsWith("|mafia")) continue;
                        String tg = ps.split("\\|")[1];
                        int ti = Integer.parseInt(tg.substring(1));
                        if (ti == i || knowsMate(i, ti)) {
                            String ms = mates(i);
                            double rc = Brain.risk("cl|" + id[i] + "|police;pol|" + id[i] + "|" + id[p] + "|mafia", ms);
                            double rq = Brain.risk("cl|" + id[i] + "|terrorist", ms);
                            if (rc <= rq + MP[0]) { spec = "police|" + id[p] + "|mafia"; fakeRole[i] = "police"; counterDone = true; }
                        }
                    }
                }
                if (spec == null) spec = fakeSpec(i);
            }
            if (spec == null) continue;
            rep[i].put(day, spec);
            String[] f = spec.split("\\|");
            claim[i] = f[0];
            if (f[0].equals("police") && !f[1].equals("-") && (f[2].equals("mafia") || f[2].equals("town"))) {
                pol.add(id[i] + "|" + f[1] + "|" + f[2]);
                if (f[2].equals("mafia")) acc.add(id[i] + "|" + f[1]);
            }
        }
    }

    String truthSpec(int i) {
        String r = actRole(i);
        int t = act[i];
        String tg = t >= 0 ? id[t] : "-";
        String res = "-";
        boolean mad = role[i].equals("madman");
        switch (r) {
            case "police":
                if (t < 0) break;
                res = mad ? (rnd.nextInt(100) < 30 ? "mafia" : "town") : (role[t].equals("mafia") ? "mafia" : "town");
                break;
            case "doctor":
                if (t >= 0 && !mad && t == killedM) res = "saved";
                break;
            case "detective":
                if (t < 0) break;
                if (mad) { res = "none"; break; }
                res = act[t] >= 0 ? "tgt:" + id[act[t]] : "none";
                break;
            case "vigilante":
                if (t >= 0) res = !alive[t] ? "kill" : "-";
                break;
            case "guardian": case "shaman": case "thug": case "reporter":
                break;
            default:
                tg = "-";
        }
        return r + "|" + tg + "|" + res;
    }

    String fakeSpec(int i) {
        List<Integer> al = aliveList();
        String ms = mates(i);
        if (fakeRole[i] == null) {
            boolean acts = act[i] >= 0;
            String[] cand = acts ? new String[]{"shaman", "police", "guardian", "doctor", "terrorist", "reporter", "soldier", "vigilante"} : new String[]{"terrorist", "vigilante", "reporter", "soldier"};
            List<String> ok = new ArrayList<>();
            for (String c : cand) { boolean taken = false; for (int j = 0; j < n; j++) if (j != i && c.equals(claim[j])) taken = true; if (!taken) ok.add(c); }
            if (ok.isEmpty()) for (String c : new String[]{"politician", "guardian", "thug", "doctor", "detective", "police", "shaman", "terrorist", "vigilante", "reporter", "soldier"}) {
                boolean taken = false; for (int j = 0; j < n; j++) if (j != i && c.equals(claim[j])) taken = true;
                if (!taken) { ok.add(c); break; }
            }
            if (ok.isEmpty()) ok.add("terrorist");
            String pick = ok.get(rnd.nextInt(ok.size()));
            double br = 99;
            if (ok.size() > 1) for (String c : ok) {
                double rk = Brain.risk("cl|" + id[i] + "|" + c, ms) + rnd.nextDouble() * 0.04;
                if (rk >= 0 && rk < br) { br = rk; pick = c; }
            }
            fakeRole[i] = pick;
        }
        String r = fakeRole[i];
        int at = act[i];
        String t = "-", res = "-";
        if (r.equals("police") || r.equals("shaman") || r.equals("doctor") || r.equals("guardian") || r.equals("thug") || r.equals("detective")) {
            // mtest.sk 와 같게: 살아 있는 대상이면 그대로, 밤에 죽은 대상이면 25% 만 그대로 말하고 대개 살아 있는 다른 사람
            if (at >= 0 && (alive[at] || ((r.equals("shaman") || r.equals("police")) && rnd.nextInt(100) < 25))) t = id[at];
            else if (at >= 0) { int o = randomOther(i); if (o >= 0) t = id[o]; }
        }
        if (r.equals("police")) {
            res = "town";
            if (at < 0 || rnd.nextInt(100) >= 25) {
                // 며칠짜리 계획: 첫날 팀원 감싸기 / 둘째 날부터 누명 대상 한 번
                int bt = -1; double br = 99;
                for (int x : al) {
                    if (x == i || pub[x] >= 0) continue;
                    double rk = Brain.risk("cl|" + id[i] + "|police;pol|" + id[i] + "|" + id[x] + "|town", ms) + rnd.nextDouble() * 0.02;
                    if (rk >= 0 && rk < br) { br = rk; bt = x; }
                }
                if (bt >= 0) t = id[bt];
                if (day >= 2 && !fpAcc[i]) {
                    int f = frameT[i];
                    if (f < 0 || !alive[f] || pub[f] >= 0) {
                        f = -1; double fs = -1e9;
                        for (int x : al) if (x != i && pub[x] < 0 && !knowsMate(i, x)) { double sc = wm("", x); if (sc > fs) { fs = sc; f = x; } }
                        frameT[i] = f;
                    }
                    if (f >= 0) {
                        double ra = Brain.risk("cl|" + id[i] + "|police;pol|" + id[i] + "|" + id[f] + "|mafia", ms);
                        if (ra >= 0 && ra <= br + MP[4]) { t = id[f]; res = "mafia"; fpAcc[i] = true; }
                    }
                }
            }
        }
        if (r.equals("doctor") && t.equals("-")) t = id[i];
        if (r.equals("detective")) { res = "none"; }
        return r + "|" + t + "|" + res;
    }

    // ---- 토론·투표
    void dayVote() {
        load();
        List<Integer> al = aliveList();
        for (int b : al) if (!liar(b)) view(b);
        boolean end = al.size() <= 6;
        String alc = aliveCsv();
        // 측정(투표 시간, 공개 관점)
        int tp = -1; double tpp = -1; boolean anyM = false;
        for (int t : al) {
            if (pub[t] >= 0) continue;
            double p = Math.min(0.999, Math.max(0.001, pm("", t)));
            boolean y = type[t] == M;
            if (y) anyM = true;
            loss += y ? -Math.log(p) : -Math.log(1 - p);
            samples++;
            if (p > tpp) { tpp = p; tp = t; }
        }
        if (anyM && tp >= 0) { topN++; if (type[tp] == M) top++; }
        // 지목(말): 각자 가장 의심하는 사람
        Map<Integer, Integer> decl = new HashMap<>();
        int[] vdn = new int[n];
        for (int b : al) {
            int t = votePick(b, end, alc, vdn);
            if (t < 0) continue;
            decl.put(b, t);
            vdn[t]++;
            acc.add(id[b] + "|" + id[t]);
            pv.add(id[b] + "|" + id[t]);
            stance[b] = day + "|" + t;
        }
        // 마피아는 지목당한 팀원을 가끔 감싼다
        for (int b : al) {
            if (type[b] != M) continue;
            for (int m : al) if (knowsMate(b, m) && vdn[m] > 0 && rnd.nextInt(100) < MP[10]) vouch.add(id[b] + "|" + id[m]);
        }
        // 동점 만들기: 마피아 팀원이 처형될 것 같으면(마피아가 아닌 사람들의 표로 1위) 마피아 표를 2위 시민에게 몰아 동점이나 역전을 만든다(동점이면 처형 없음)
        if (rnd.nextDouble() < MP[9]) {
            double[] tv = new double[n];
            int k = 0;
            for (Map.Entry<Integer, Integer> e : decl.entrySet()) {
                int b = e.getKey();
                if (type[b] == M) { k++; continue; }
                if (b == thugBlock) continue;
                tv[e.getValue()] += role[b].equals("politician") ? 2 : 1;
            }
            int t1 = -1; double v1 = 0;
            for (int t = 0; t < n; t++) if (tv[t] > v1) { v1 = tv[t]; t1 = t; }
            if (t1 >= 0 && type[t1] == M && k > 0) {
                int c = -1; double vc = -1;
                for (int t : al) if (t != t1 && type[t] != M && tv[t] > vc) { vc = tv[t]; c = t; }
                if (c >= 0 && vc + k >= v1) {
                    for (int b : al) if (type[b] == M && b != thugBlock) decl.put(b, c);
                }
            }
        }
        // 투표
        double[] votes = new double[n];
        for (Map.Entry<Integer, Integer> e : decl.entrySet()) {
            int b = e.getKey();
            if (b == thugBlock) continue;
            votes[e.getValue()] += role[b].equals("politician") ? 2 : 1;
        }
        int ex = -1; double bv = 0; boolean tie = false;
        for (int t = 0; t < n; t++) {
            if (votes[t] > bv) { bv = votes[t]; ex = t; tie = false; }
            else if (votes[t] == bv && bv > 0) tie = true;
        }
        if (ex < 0 || tie) return;
        if (role[ex].equals("politician")) { pub[ex] = C; pubRole[ex] = "politician"; return; }
        alive[ex] = false;
        if (role[ex].equals("jester")) { winner = "neutral"; return; }
        if (role[ex].equals("terrorist")) {
            final int te = ex;
            int t = argmax(te, x -> wm(id[te], x), true);
            if (t >= 0) alive[t] = false;
        }
    }

    int votePick(int b, boolean end, String alc, int[] vdn) {
        if (role[b].equals("jester")) return randomOther(b);
        int best = -1; double bs = -1e18;
        for (int t : aliveList()) {
            if (t == b) continue;
            double s = rnd.nextDouble() * 10;
            if ((day + "|" + t).equals(stance[b])) s += liar(b) ? 40 : tp(4);
            if (liar(b)) {
                if (knowsMate(b, t)) s -= 500;
                if (pub[t] == C) s -= 200;
                s += vdn[t] * (end ? MP[6] : MP[5]);
                double pf = wm("", t);
                if (pf > 0) s += pf * MP[7];
            } else {
                String k = know[b].get(id[t]);
                if ("M".equals(k)) s += 500;
                else if ("T".equals(k)) s -= 500;
                else if (pub[t] >= 0) s += pub[t] == C ? -1000 : 400;
                else s += wm(id[b], t);
                // mtest.sk 와 같게: 자기도 의심하는 사람이면 남의 결론을 많이 따라간다(표 갈림 막기)
                s += vdn[t] * (wm(id[b], t) > 20 ? tp(3) : 4);
                // hard: 직업이 겹친 둘(둘 다 살아 있음) 중 하나는 확신(60%)이 없으면 처형하지 않는다
                if (!end && "hard".equals(townLevel) && pub[t] < 0 && claim[t] != null && Brain.UNIQUE.contains(claim[t]) && pm(id[b], t) < tp(1)) {
                    for (int o : aliveList()) if (o != t && claim[t].equals(claim[o])) { s -= tp(0); break; }
                }
                if (!end) s -= protect(b, t) * tp(2);
                else {
                    double eg = Brain.endgame(id[b], cons(b), alc, id[t]);
                    if (eg >= 0) s += eg * 600;
                }
            }
            if (s > bs) { bs = s; best = t; }
        }
        return best;
    }

    String winCheck() {
        if (!winner.isEmpty()) return winner;
        int m = 0, s = 0, nn = 0, c = 0;
        for (int i = 0; i < n; i++) {
            if (!alive[i] || role[i].equals("jester")) continue;
            switch (type[i]) { case M: m++; break; case S: s++; break; case N: nn++; break; default: c++; }
        }
        if (m == 0 && nn == 0) return "citizen";
        if (m == 0 && c == 0 && nn > 0) return "neutral";
        if (m > 0 && nn == 0 && m + s >= c) return "mafia";
        if (m + s + nn + c == 0) return "draw";
        return "";
    }

    /** 한 판 */
    String play() {
        for (int k = 0; k < 12; k++) {
            night();
            String w = winCheck(); if (!w.isEmpty()) return w;
            reports();
            dayVote();
            w = winCheck(); if (!w.isEmpty()) return w;
        }
        return "draw";
    }
}
