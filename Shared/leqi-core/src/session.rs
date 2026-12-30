//! Decisions are pure: the hardware callbacks, clock and state storage remain native.
#[no_mangle]
pub extern "C" fn lq_link_action(
    authorized: bool,
    bluetooth: bool,
    started: bool,
    ready: bool,
) -> i32 {
    match (authorized, bluetooth, started, ready) {
        (false, _, _, _) => 0, // needs authorization / SDK link
        (_, false, _, _) => 1, // wait for Bluetooth
        (_, _, _, true) => 4,  // ready
        (_, _, true, _) => 3,  // already opening
        _ => 2,                // open companion
    }
}

#[no_mangle]
pub extern "C" fn lq_update_due(age_ms: i64, checking: bool, now_ms: i64, retry_ms: i64) -> bool {
    !checking && now_ms >= retry_ms && !(0..21_600_000).contains(&age_ms)
}

/// A snapshot should include events in progress but exclude ones which have ended.
#[no_mangle]
pub extern "C" fn lq_event_visible(start: i64, end: i64, now: i64, until: i64) -> bool {
    let expiry = if end > start {
        end
    } else {
        start.saturating_add(60_000)
    };
    now < until && start < until && expiry > now
}

/// Filter unavailable dashboard fields without sending token or endpoint across the bridge.
/// # Safety
/// Caller provides len readable bytes.
#[no_mangle]
pub unsafe extern "C" fn lq_home_available(p: *const u8, len: usize) -> bool {
    if p.is_null() || len == 0 || len > 262144 {
        return false;
    }
    let s = std::slice::from_raw_parts(p, len).trim_ascii();
    !s.is_empty()
        && ![b"null".as_slice(), b"unknown", b"unavailable"]
            .iter()
            .any(|v| s.eq_ignore_ascii_case(v))
}

/// Parse the portion after the verified request/shot id. Zero means legacy saved reply.
/// # Safety
/// Caller supplies len readable bytes, from an already matched camera reply.
#[no_mangle]
pub unsafe extern "C" fn lq_photo_id(p: *const u8, len: usize) -> i64 {
    if p.is_null() || len == 0 || len > 256 {
        return -1;
    }
    let reply = std::slice::from_raw_parts(p, len);
    if reply == b"saved" {
        return 0;
    }
    let Some(rest) = reply.strip_prefix(b"saved:") else {
        return -1;
    };
    let n = rest.iter().take_while(|v| v.is_ascii_digit()).count();
    if n == 0
        || n > 19
        || rest
            .get(n)
            .is_some_and(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
    {
        return -1;
    }
    std::str::from_utf8(&rest[..n])
        .ok()
        .and_then(|v| v.parse::<i64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(-1)
}

/// # Safety
/// Caller supplies len readable bytes from a matched audio response.
#[no_mangle]
pub unsafe extern "C" fn lq_audio_status(p: *const u8, len: usize) -> i32 {
    if p.is_null() || len == 0 || len > 256 {
        return 0;
    }
    let s = std::slice::from_raw_parts(p, len);
    let word = s
        .split(|b| !(b.is_ascii_alphanumeric() || *b == b'_'))
        .next()
        .unwrap_or_default();
    match word {
        b"paused" => 1,
        b"no_playback" => 2,
        b"unconfirmed" => 3,
        b"busy" => 4,
        b"opened" => 5,
        _ => 0,
    }
}

/// A transfer cannot advance beyond its announced payload or stall on an empty chunk.
#[no_mangle]
pub extern "C" fn lq_block(total: i64, offset: i64, length: i64) -> bool {
    total > 0 && (0..total).contains(&offset) && length > 0 && length <= total - offset
}
