use std::slice;

#[repr(C)]
#[derive(Default)]
pub struct Levels {
    pub rms: f32,
    pub peak: f32,
}

fn levels(samples: impl Iterator<Item = f32>, count: usize) -> Levels {
    let (mut energy, mut peak) = (0.0f64, 0.0f32);
    for value in samples {
        if !value.is_finite() {
            continue;
        }
        peak = peak.max(value.abs());
        energy += (value as f64).powi(2);
    }
    Levels {
        rms: (energy / count.max(1) as f64).sqrt() as f32,
        peak,
    }
}

/// # Safety
/// Caller provides count readable aligned samples. Pointers never escape the call.
#[no_mangle]
pub unsafe extern "C" fn lq_levels_f32(input: *const f32, count: usize) -> Levels {
    if input.is_null() || count > 16_777_216 {
        return Levels::default();
    }
    levels(slice::from_raw_parts(input, count).iter().copied(), count)
}

/// # Safety
/// Caller provides count readable aligned samples.
#[no_mangle]
pub unsafe extern "C" fn lq_levels_i16(input: *const i16, count: usize) -> Levels {
    if input.is_null() || count > 16_777_216 {
        return Levels::default();
    }
    levels(
        slice::from_raw_parts(input, count)
            .iter()
            .map(|&s| s as f32),
        count,
    )
}

/// Both inputs use full scale = 1.0, elapsed times in seconds.
#[no_mangle]
pub extern "C" fn lq_feedback(
    previous: f64,
    rms: f32,
    peak: f32,
    duration: f64,
    speaker: bool,
) -> f64 {
    if speaker && (rms >= 0.25 || (rms >= 0.06 && peak <= 2.4 * rms)) {
        previous + duration
    } else {
        (previous - duration * 2.).max(0.)
    }
}

#[no_mangle]
pub extern "C" fn lq_intercom(length: i64, limit: i32) -> bool {
    (2..=i64::from(limit.min(64000))).contains(&length) && length % 2 == 0
}

/// # Safety
/// Input contains len bytes, output has len/2 disjoint writable floats.
#[no_mangle]
pub unsafe extern "C" fn lq_decode(input: *const u8, len: usize, output: *mut f32) -> bool {
    if input.is_null() || output.is_null() || !lq_intercom(len as i64, 64000) {
        return false;
    }
    for (pair, v) in slice::from_raw_parts(input, len)
        .as_chunks::<2>()
        .0
        .iter()
        .zip(slice::from_raw_parts_mut(output, len / 2))
    {
        *v = i16::from_le_bytes([pair[0], pair[1]]) as f32 / 32768.;
    }
    true
}

/// # Safety
/// out has at least 44 writable bytes. PCM16 mono, little endian.
#[no_mangle]
pub unsafe extern "C" fn lq_wave(out: *mut u8, len: i64, rate: u32) -> bool {
    if out.is_null() || !(0..=u32::MAX as i64 - 36).contains(&len) || !(1..=384000).contains(&rate)
    {
        return false;
    }
    let mut h = *b"RIFF....WAVEfmt ....................data....";
    for (at, value) in [
        (4, len as u32 + 36),
        (16, 16),
        (20, 0x00010001),
        (24, rate),
        (28, rate * 2),
        (32, 0x00100002),
        (40, len as u32),
    ] {
        h[at..at + 4].copy_from_slice(&value.to_le_bytes());
    }
    std::ptr::copy_nonoverlapping(h.as_ptr(), out, h.len());
    true
}

fn peak(pcm: &[u8]) -> i32 {
    pcm.as_chunks::<2>()
        .0
        .iter()
        .map(|p| i32::from(i16::from_le_bytes([p[0], p[1]])).abs())
        .max()
        .unwrap_or(0)
}

/// # Safety
/// data has len readable bytes.
#[no_mangle]
pub unsafe extern "C" fn lq_peak(data: *const u8, len: usize) -> i32 {
    if data.is_null() || len > i32::MAX as usize {
        return 0;
    }
    peak(slice::from_raw_parts(data, len))
}

/// # Safety
/// data has len exclusively writable bytes. Ignore a trailing partial sample.
#[no_mangle]
pub unsafe extern "C" fn lq_normalize(data: *mut u8, len: usize) -> f32 {
    if data.is_null() || len > i32::MAX as usize {
        return 1.;
    }
    let pcm = slice::from_raw_parts_mut(data, len);
    let p = peak(pcm);
    if !(100..23000).contains(&p) {
        return 1.;
    }
    let gain = (23000. / p as f32).min(32.);
    for pair in pcm.as_chunks_mut::<2>().0 {
        let v = i16::from_le_bytes([pair[0], pair[1]]) as f32 * gain;
        pair.copy_from_slice(&((v + 0.5).floor() as i16).to_le_bytes());
    }
    gain
}

/// # Safety
/// samples and delay are disjoint mutable arrays with count and size samples respectively.
#[no_mangle]
pub unsafe extern "C" fn lq_monitor(
    samples: *mut i16,
    count: usize,
    delay: *mut i16,
    size: usize,
    pos: usize,
    gain: f32,
    reverb: bool,
) -> i32 {
    if samples.is_null() || delay.is_null() || pos >= size || size > 1_000_000 || count > 1_000_000
    {
        return -1;
    }
    let ring = slice::from_raw_parts_mut(delay, size);
    let mut cursor = pos;
    for sample in slice::from_raw_parts_mut(samples, count) {
        let dry = *sample as f32 * gain;
        let wet = if reverb {
            ring[cursor] as f32 * 0.24
        } else {
            0.
        };
        *sample = (28000. * (((dry + wet) / 28000.) as f64).tanh()) as i16;
        ring[cursor] = *sample;
        cursor = (cursor + 1) % size;
    }
    cursor as i32
}
