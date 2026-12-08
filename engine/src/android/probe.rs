//! Game detection on a worker thread. Copying a full-screen readback and scanning it takes
//! longer than a frame, so the render thread only hands over a mapped buffer and moves on.

use crate::detect::{self, Detection};
use std::sync::mpsc::{channel, Receiver, Sender, TryRecvError};
use std::thread::JoinHandle;

struct Job {
    ptr: usize,
    len: usize,
    width: usize,
    height: usize,
    threshold: u8,
}

enum Msg {
    /// The worker has its own copy; the mapped buffer can be released.
    Copied,
    Done(Finding),
}

/// One probe's result.
#[derive(Clone, Copy)]
pub struct Finding {
    pub detection: Option<Detection>,
    /// The capture holds the screen turned the other way (see [detect::rotated_screen]).
    pub rotated: bool,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum State {
    Idle,
    /// The worker is reading the mapped buffer.
    Copying,
    Detecting,
}

pub struct Detector {
    jobs: Option<Sender<Job>>,
    msgs: Receiver<Msg>,
    thread: Option<JoinHandle<()>>,
    state: State,
}

/// What [Detector::poll] found since the last call.
pub struct Poll {
    /// The mapped buffer handed to [Detector::submit] is no longer read and can be unmapped.
    pub released: bool,
    /// A finished probe.
    pub result: Option<Finding>,
}

impl Detector {
    pub fn new() -> Self {
        let (job_tx, job_rx) = channel::<Job>();
        let (msg_tx, msg_rx) = channel();
        let thread = std::thread::Builder::new()
            .name("shaderlay-detect".into())
            .spawn(move || {
                let mut buf = Vec::new();
                while let Ok(job) = job_rx.recv() {
                    buf.clear();
                    // Safety: the submitter keeps the buffer mapped until it receives `Copied`.
                    buf.extend_from_slice(unsafe { std::slice::from_raw_parts(job.ptr as *const u8, job.len) });
                    if msg_tx.send(Msg::Copied).is_err() {
                        break;
                    }
                    let frame = detect::Frame {
                        data: &buf,
                        width: job.width,
                        height: job.height,
                        stride: job.width * 4,
                    };
                    let found = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                        let content = detect::content_rect(&frame, job.threshold);
                        Finding {
                            detection: content.and_then(|r| detect::detect_in(&frame, r)),
                            rotated: content.is_some_and(|r| detect::rotated_screen(&frame, r)),
                        }
                    }))
                    .unwrap_or(Finding { detection: None, rotated: false });
                    if msg_tx.send(Msg::Done(found)).is_err() {
                        break;
                    }
                }
            })
            .ok();
        Self {
            jobs: Some(job_tx),
            msgs: msg_rx,
            thread,
            state: State::Idle,
        }
    }

    pub fn idle(&self) -> bool {
        self.state == State::Idle
    }

    /// Start detecting a top-down RGBA image. Returns false if the worker isn't available,
    /// in which case the buffer can be released straight away.
    ///
    /// # Safety
    /// `ptr..ptr+len` must stay readable until [Detector::poll] or [Detector::finish] reports it
    /// released.
    pub unsafe fn submit(&mut self, ptr: *const u8, len: usize, width: usize, height: usize, threshold: u8) -> bool {
        let job = Job {
            ptr: ptr as usize,
            len,
            width,
            height,
            threshold,
        };
        match &self.jobs {
            Some(tx) if self.state == State::Idle && tx.send(job).is_ok() => {
                self.state = State::Copying;
                true
            }
            _ => false,
        }
    }

    /// Never blocks.
    pub fn poll(&mut self) -> Poll {
        let mut p = Poll { released: false, result: None };
        loop {
            match self.msgs.try_recv() {
                Ok(Msg::Copied) => {
                    p.released = true;
                    self.state = State::Detecting;
                }
                Ok(Msg::Done(d)) => {
                    p.result = Some(d);
                    self.state = State::Idle;
                }
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => {
                    // The worker is gone; nothing reads the buffer any more.
                    p.released |= self.state == State::Copying;
                    self.state = State::Idle;
                    break;
                }
            }
        }
        p
    }

    /// Wait until the worker no longer reads a submitted buffer. Returns true if one was
    /// submitted and still needs releasing.
    pub fn finish(&mut self) -> bool {
        if self.state != State::Copying {
            return false;
        }
        while let Ok(m) = self.msgs.recv() {
            if matches!(m, Msg::Copied) {
                break;
            }
        }
        self.state = State::Detecting;
        true
    }
}

impl Drop for Detector {
    fn drop(&mut self) {
        self.jobs = None;
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}
