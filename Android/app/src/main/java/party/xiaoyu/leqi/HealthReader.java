package party.xiaoyu.leqi;

import android.content.Context;
import android.health.connect.*;
import android.health.connect.datatypes.*;
import android.health.connect.datatypes.units.Energy;
import android.os.OutcomeReceiver;
import java.time.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Called on a worker, only for a foreground, user-initiated refresh. */
@androidx.annotation.RequiresApi(34)
final class HealthReader {
  private final HealthConnectManager manager;
  private final Context context;
  private final Instant now = Instant.now();
  private final ZoneId zone = ZoneId.systemDefault();
  private final ZonedDateTime today = now.atZone(zone).toLocalDate().atStartOfDay(zone);
  private final DataOrigin mi = new DataOrigin.Builder().setPackageName("com.mi.health").build();
  private int failures;

  HealthReader(Context context) {
    this.context = context;
    manager = context.getSystemService(HealthConnectManager.class);
  }

  private static <T> OutcomeReceiver<T,HealthConnectException> callback(CompletableFuture<T> f) {
    return new OutcomeReceiver<T,HealthConnectException>() {
      public void onResult(T value) { f.complete(value); }
      public void onError(HealthConnectException e) { f.completeExceptionally(e); }
    };
  }
  private TimeInstantRangeFilter range(Instant start,Instant end) {
    return new TimeInstantRangeFilter.Builder().setStartTime(start).setEndTime(end).build();
  }
  private <T> T total(AggregationType<T> type, Instant start, Instant end) throws Exception {
    CompletableFuture<AggregateRecordsResponse<T>> f=new CompletableFuture<>();
    manager.aggregate(new AggregateRecordsRequest.Builder<T>(range(start,end))
        .addDataOriginsFilter(mi).addAggregationType(type).build(),Runnable::run,callback(f));
    return f.get(5,TimeUnit.SECONDS).get(type);
  }

  private <T extends android.health.connect.datatypes.Record> void latest(
      Class<T> type, JSONObject out, boolean pulse) throws Exception {
    long token=-1, latest=0;
    int value=-1;
    for (int page=0;page<10;page++) {
      ReadRecordsRequestUsingFilters.Builder<T> req=new ReadRecordsRequestUsingFilters.Builder<>(type);
      req.setTimeRangeFilter(range(now.minusSeconds(pulse?86400:604800),now)).setPageSize(100);
      if (pulse) req.addDataOrigins(mi);
      if(token==-1) req.setAscending(false); else req.setPageToken(token);
      CompletableFuture<ReadRecordsResponse<T>> f=new CompletableFuture<>();
      manager.readRecords(req.build(),Runnable::run,callback(f));
      ReadRecordsResponse<T> res=f.get(5,TimeUnit.SECONDS);
      for(T item:res.getRecords()) {
        if(item.getMetadata().getRecordingMethod()==Metadata.RECORDING_METHOD_MANUAL_ENTRY) continue;
        if (pulse) {
          for (HeartRateRecord.HeartRateSample sample:((HeartRateRecord)item).getSamples()) {
            long t=sample.getTime().getEpochSecond();
            if(t>latest && t<=now.getEpochSecond() && sample.getBeatsPerMinute()>0) {
              latest=t;
              value=(int)sample.getBeatsPerMinute();
            }
          }
        } else {
          HeartRateVariabilityRmssdRecord sample=(HeartRateVariabilityRmssdRecord)item;
          long t=sample.getTime().getEpochSecond();
          if(t>latest && t<=now.getEpochSecond() && sample.getHeartRateVariabilityMillis()>0) {
            latest=t;
            value=(int)Math.round(sample.getHeartRateVariabilityMillis()*100);
          }
        }
      }
      token=res.getNextPageToken();
      if(latest!=0 || token==-1) break;
    }
    if(value>0) out.put(pulse?"bpm":"rmssd",value).put(pulse?"bt":"rmssdt",latest);
  }
  JSONObject read() throws Exception {
    JSONObject out=new JSONObject().put("ts",now.getEpochSecond());
    if(manager==null) return out.put("failed",1);
    for(String permission:HealthPanel.PERMISSIONS) {
      if(Thread.interrupted()) throw new InterruptedException();
      if(context.checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED) continue;
      try {
        switch(permission.substring(permission.lastIndexOf('.')+1)) {
          case "READ_HEART_RATE": latest(HeartRateRecord.class,out,true); break;
          case "READ_HEART_RATE_VARIABILITY": latest(HeartRateVariabilityRmssdRecord.class,out,false); break;
          case "READ_STEPS": out.put("steps",total(StepsRecord.STEPS_COUNT_TOTAL,today.toInstant(),now)); break;
          case "READ_ACTIVE_CALORIES_BURNED":
            Energy energy=total(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL,today.toInstant(),now);
            if(energy!=null)out.put("kcal",Math.round(energy.getInCalories()/1000));
            break;
          case "READ_EXERCISE":
            Long duration=total(ExerciseSessionRecord.EXERCISE_DURATION_TOTAL,today.toInstant(),now);
            if(duration!=null)out.put("exercise",Math.round(duration/60000.0));
            break;
          case "READ_SLEEP":
            Instant noon=today.withHour(12).toInstant();
            Long sleep=total(SleepSessionRecord.SLEEP_DURATION_TOTAL,today.minusDays(1).withHour(18).toInstant(),now.isBefore(noon)?now:noon);
            if(sleep!=null)out.put("sleep",Math.round(sleep/60000.0));
            break;
        }
      } catch(InterruptedException e) { throw e; }
      catch(Exception e) { failures++; }
    }
    return out.put("failed",failures);
  }
}
