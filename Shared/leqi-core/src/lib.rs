//! Shared, synchronous kernels. Time, storage, permissions and transport belong to the caller.
mod audio;
mod imaging;
pub use audio::*;
pub use imaging::*;

/// Length of the i-th part of a ceil-divided transfer. Never trust a wire length.
#[no_mangle]
pub extern "C" fn lq_fragment(total: i64, parts: i32, index: i32) -> i64 {
    if total <= 0 || parts <= 0 || !(0..parts).contains(&index) {
        return -1;
    }
    let n = parts as i64;
    let width = total / n + i64::from(total % n != 0);
    total
        .saturating_sub(width.saturating_mul(index as i64))
        .clamp(0, width)
}

#[no_mangle]
pub extern "C" fn lq_snapshot(received: i64, offset: i64, total: i64, expected: i64) -> i32 {
    if !(2..=192 * 1024).contains(&total)
        || received != offset
        || !(0..total).contains(&offset)
        || (expected != -1 && total != expected)
    {
        return -1;
    }
    (total - offset).min(240) as i32
}

#[no_mangle]
pub extern "C" fn lq_viewfinder(length: i64, minimum: i32) -> bool {
    (29..=32).contains(&minimum) && (minimum as i64..=1_048_576).contains(&length)
}

#[no_mangle]
pub extern "C" fn lq_resume(size: i64, partial: i64) -> i64 {
    if (0..=size).contains(&partial) {
        partial
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn lq_media_progress(size: i64, done: i64) -> i32 {
    if size <= 0 {
        return 0;
    }
    ((done.clamp(0, size) as i128 * 100) / size as i128) as i32
}

#[no_mangle]
pub extern "C" fn lq_hrv(now: i64, measured: i64, hundredths: i32) -> bool {
    (1..=999999).contains(&hundredths) && (-120..=604800).contains(&now.saturating_sub(measured))
}

#[no_mangle]
pub extern "C" fn lq_retry_seconds(failures: i32) -> i32 {
    (2 << failures.clamp(0, 5)).min(60)
}

/// Slot zero fires immediately. Keep deadlines anchored to start, skip missed shots.
#[no_mangle]
pub extern "C" fn lq_frames(interval: i64, duration: i64) -> i32 {
    if !(3..=3600).contains(&interval) || !(interval..=86400).contains(&duration) {
        return 0;
    }
    (1 + (duration - 1) / interval) as i32
}

#[no_mangle]
pub extern "C" fn lq_next_slot(slot: i64, elapsed: i64, interval: i64) -> i64 {
    if slot < 0 || elapsed < 0 || interval <= 0 {
        return -1;
    }
    let by_clock = elapsed / interval + i64::from(elapsed % interval != 0);
    slot.saturating_add(1).max(by_clock)
}

mod session;
pub use session::*;
