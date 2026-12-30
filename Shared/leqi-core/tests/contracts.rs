use leqi_core::*;

#[test]
fn transfer_partitions_reassemble() {
    for size in 1..=513 {
        for parts in 1..=16 {
            let sizes = (0..parts).map(|i| lq_fragment(size, parts, i));
            assert_eq!(sizes.sum::<i64>(), size);
        }
    }
    assert_eq!(lq_fragment(i64::MAX, 2, 1), i64::MAX / 2);
    assert_eq!(lq_fragment(12, 2, 2), -1);
    assert_eq!(lq_fragment(12, 0, 0), -1);
}

#[test]
fn snapshot_rejects_replay_and_size_changes() {
    assert_eq!(lq_snapshot(0, 0, 241, -1), 240);
    assert_eq!(lq_snapshot(240, 240, 241, 241), 1);
    for args in [
        (240, 0, 241, 241),
        (240, 240, 242, 241),
        (0, 0, 196609, -1),
        (0, 0, 1, -1),
        (240, 240, 240, 240),
    ] {
        assert_eq!(lq_snapshot(args.0, args.1, args.2, args.3), -1);
    }
}

#[test]
fn media_resume_and_overflow() {
    assert_eq!(lq_resume(400, 200), 200);
    assert_eq!(lq_resume(400, 401), 0);
    assert_eq!(lq_media_progress(3, 2), 66);
    assert_eq!(lq_media_progress(i64::MAX, i64::MAX), 100);
    assert!(!lq_block(5, 2, 0));
    assert!(!lq_block(i64::MAX, 1, i64::MAX));
    assert!(lq_block(9, 8, 1));
    assert!(!lq_viewfinder(28, 29));
    assert!(lq_viewfinder(32, 32));
    assert!(!lq_viewfinder(1048577, 32));
}

#[test]
fn hrv_import_time_window() {
    assert!(lq_hrv(1_000_000, 395200, 1));
    assert!(lq_hrv(1_000_000, 1000120, 999999));
    assert!(!lq_hrv(1_000_000, 395199, 1));
    assert!(!lq_hrv(1_000_000, 1000121, 1));
    assert!(!lq_hrv(1_000_000, 1000000, 0));
    assert_eq!(
        (0..7).map(lq_retry_seconds).collect::<Vec<_>>(),
        [2, 4, 8, 16, 32, 60, 60]
    );
}

#[test]
fn capture_clock_never_repeats_a_slot() {
    assert_eq!(lq_frames(5, 30), 6);
    assert_eq!(lq_frames(5, 31), 7);
    assert_eq!(lq_frames(0, 5), 0);
    assert_eq!(lq_frames(3, 86400), 28800);
    assert_eq!(lq_next_slot(0, 5000, 5000), 1);
    assert_eq!(lq_next_slot(0, 5001, 5000), 2);
    assert_eq!(lq_next_slot(4, 20001, 5000), 5);
    assert_eq!(lq_next_slot(i64::MAX, i64::MAX, 1), i64::MAX);
}

#[test]
fn feedback_reduces_on_quiet_or_headphones() {
    let mut time = 0.;
    for _ in 0..33 {
        time = lq_feedback(time, 0.07, 0.10, 0.02, true);
    }
    assert!(time >= 0.65);
    assert!(lq_feedback(time, 0.9, 1., 0.02, false) < 0.65);
    assert_eq!(lq_feedback(time, 0.01, 0.1, 1., true), 0.);
    assert_eq!(lq_feedback(0., 0.1, 0.4, 1., true), 0.);
}

#[test]
fn pcm_levels_and_intercom() {
    let pcm = [i16::MIN, 0, 16384, 16384];
    let channels = [-1f32, 0., 0.5, 0.5];
    let mut decoded = [0f32; 4];
    let bytes: Vec<_> = pcm.iter().flat_map(|x| x.to_le_bytes()).collect();
    unsafe {
        let v = lq_levels_i16(pcm.as_ptr(), 4);
        let f = lq_levels_f32(channels.as_ptr(), 4);
        assert_eq!(v.peak, 32768.);
        assert_eq!(v.rms / 32768., f.rms);
        assert!(lq_decode(bytes.as_ptr(), 8, decoded.as_mut_ptr()));
        assert_eq!(channels, decoded);
        assert!(!lq_decode(bytes.as_ptr(), 7, decoded.as_mut_ptr()));
    }
}

#[test]
fn wave_matches_pcm16_contract() {
    let mut header = [0; 44];
    unsafe {
        assert!(lq_wave(header.as_mut_ptr(), 32000, 16000));
        assert!(!lq_wave(header.as_mut_ptr(), i64::MAX, 16000));
    }
    assert_eq!(&header[..4], b"RIFF");
    assert_eq!(&header[8..16], b"WAVEfmt ");
    assert_eq!(&header[36..40], b"data");
    for (at, value) in [
        (4, 32036u32),
        (16, 16),
        (20, 65537),
        (24, 16000),
        (28, 32000),
        (32, 1048578),
        (40, 32000),
    ] {
        assert_eq!(&header[at..at + 4], &value.to_le_bytes());
    }
}

#[test]
fn gain_preserves_silence_and_clipping_limits() {
    for sample in [0i16, 99, 100, 1000, 22999, 23000, 32767, i16::MIN] {
        let mut bytes = sample.to_le_bytes();
        let gain = unsafe { lq_normalize(bytes.as_mut_ptr(), 2) };
        if (100..23000).contains(&sample) {
            assert!(gain <= 32. && i16::from_le_bytes(bytes) <= 23000);
        } else {
            assert_eq!(gain, 1.);
            assert_eq!(i16::from_le_bytes(bytes), sample);
        }
    }
}

#[test]
fn panorama_motion_and_sampling() {
    assert_eq!(lq_pano_samples(120., 240), 240);
    assert_eq!(lq_pano_samples(120., 12000), 720);
    assert!(lq_pan_shift(-10., 5., 100, 100));
    assert!(!lq_pan_shift(f64::NAN, 0., 100, 100));
    assert_eq!(lq_slow_ratio(60.), 2.);
    assert_eq!(lq_slow_ratio(120.), 4.);
    assert_eq!(lq_slow_ratio(f64::INFINITY), 0.);
    assert!(lq_stack_count(16) && !lq_stack_count(17));
}

#[test]
fn matching_projection_and_flat_field() {
    let image: Vec<u8> = (0..96 * 72).map(|i| (i % 251) as u8).collect();
    let flat = vec![42u8; image.len()];
    let corr = |b: &[u8]| unsafe {
        lq_correlation(image.as_ptr(), b.as_ptr(), b.len(), 96, 72, 48., 0., 0., 2)
    };
    assert!((corr(&image) - 1.).abs() < 1e-10);
    assert_eq!(corr(&flat), -1.);
    assert_eq!(corr(&image[1..]), -1.);
}

#[test]
fn padded_shared_chroma_and_undersized_planes() {
    let colors = [0xff_ff_00_00; 8];
    let mut y = [0xaa; 12];
    let mut uv = [0xbb; 4];
    let chroma = uv.as_mut_ptr();
    let mut planes = [
        Plane {
            data: y.as_mut_ptr(),
            capacity: 12,
            row: 6,
            pixel: 1,
        },
        Plane {
            data: chroma,
            capacity: 4,
            row: 4,
            pixel: 2,
        },
        Plane {
            data: chroma.wrapping_add(1),
            capacity: 2,
            row: 4,
            pixel: 2,
        },
    ];
    unsafe {
        assert!(!lq_yuv(colors.as_ptr(), 8, 4, 2, planes.as_ptr()));
        assert_eq!(y, [0xaa; 12]);
        planes[2].capacity = 3;
        assert!(lq_yuv(colors.as_ptr(), 8, 4, 2, planes.as_ptr()));
    }
    assert_eq!(y, [82, 82, 82, 82, 170, 170, 82, 82, 82, 82, 170, 170]);
    assert_eq!(uv, [90, 240, 90, 240]);
}

#[test]
fn companion_and_dashboard() {
    assert_eq!(lq_link_action(true, true, false, false), 2);
    assert_eq!(lq_link_action(true, true, true, false), 3);
    assert_eq!(lq_link_action(true, false, true, true), 1);
    assert_eq!(lq_link_action(false, true, true, true), 0);
    assert_eq!(lq_link_action(true, true, true, true), 4);
    assert!(lq_event_visible(5, 10, 7, 100));
    assert!(!lq_event_visible(5, 10, 10, 100));
    assert!(!lq_update_due(1, false, 10, 9));
    assert!(lq_update_due(21_600_000, false, 10, 9));
    let state = b" UNAVAILABLE ";
    assert!(!unsafe { lq_home_available(state.as_ptr(), state.len()) });
}

#[test]
fn camera_and_bluetooth_replies() {
    let photo = |s: &str| unsafe { lq_photo_id(s.as_ptr(), s.len()) };
    assert_eq!(photo("saved:12345"), 12345);
    assert_eq!(photo("saved"), 0);
    for s in [
        "saved:",
        "saved:0",
        "saved:-1",
        "saved:14a",
        "saved:9999999999999999999",
        "busy",
    ] {
        assert_eq!(photo(s), -1)
    }
    assert_eq!(unsafe { lq_audio_status(b"no_playback".as_ptr(), 11) }, 2);
}
