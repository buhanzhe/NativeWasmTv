package xiao.bu.tv;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Dates come from usable EPG entries, never a synthetic seven-day range. */
final class EpgGuideDays {
    static List<Long> available(List<EpgManager.Program> programs,double catchupDays,long now) {
        if(programs==null||programs.isEmpty())return Collections.emptyList();
        long today=EpgManager.dayStart(now);
        long earliest=EpgManager.dayStart(today-(long)(Math.max(0,catchupDays)*86400000L));
        TreeSet<Long> dates=new TreeSet<Long>();
        for(EpgManager.Program p:programs){
            if(p.stopMillis<=p.startMillis||p.stopMillis<=earliest)continue;
            dates.add(Math.max(earliest,EpgManager.dayStart(p.startMillis)));
            if (p.startMillis < today && p.stopMillis > today) dates.add(today);
        }
        return Collections.unmodifiableList(new ArrayList<Long>(dates));
    }
    static long nextDay(long day) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(day);
        calendar.add(Calendar.DATE, 1);
        return calendar.getTimeInMillis();
    }

    static boolean hasProgramsBetween(List<EpgManager.Program> programs, long start, long stop) {
        for (EpgManager.Program program : programs) {
            if (program.startMillis >= stop) break;
            if (program.stopMillis > start) return true;
        }
        return false;
    }

    private EpgGuideDays(){}
}
