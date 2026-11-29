// ttysniff: liest per ptrace mit, was ein Prozess über einen bestimmten fd (z.B. /dev/ttyS1) liest/schreibt.
// Nur lesend; löst sich nach -t Sekunden von allen Threads.
package main

import (
	"encoding/hex"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"

	"golang.org/x/sys/unix"
)

const (
	sysRead   = 63
	sysWrite  = 64
	sysReadv  = 65
	sysWritev = 66
	sysPread  = 67
	sysPwrite = 68
)

type entry struct {
	nr   uint64
	fd   uint64
	buf  uint64
	cnt  uint64
	in   bool
}

func main() {
	pid := flag.Int("p", 0, "pid")
	fdWant := flag.Int("fd", -1, "fd (z.B. 61); -1 = per Pfad suchen")
	path := flag.String("path", "/dev/ttyS1", "Pfad des fd")
	secs := flag.Int("t", 30, "Sekunden")
	flag.Parse()
	runtime.LockOSThread()

	fd := *fdWant
	if fd < 0 {
		ents, _ := os.ReadDir(fmt.Sprintf("/proc/%d/fd", *pid))
		for _, e := range ents {
			l, _ := os.Readlink(filepath.Join(fmt.Sprintf("/proc/%d/fd", *pid), e.Name()))
			if l == *path {
				fd, _ = strconv.Atoi(e.Name())
			}
		}
	}
	if fd < 0 {
		fmt.Fprintln(os.Stderr, "fd nicht gefunden")
		os.Exit(1)
	}
	fmt.Printf("# pid %d fd %d (%s) für %ds\n", *pid, fd, *path, *secs)

	tasks, _ := os.ReadDir(fmt.Sprintf("/proc/%d/task", *pid))
	attached := map[int]bool{}
	for _, t := range tasks {
		tid, _ := strconv.Atoi(t.Name())
		if err := unix.PtraceSeize(tid); err != nil {
			fmt.Println("# seize", tid, err)
			continue
		}
		attached[tid] = true
		unix.PtraceInterrupt(tid)
	}
	fmt.Printf("# %d Threads angehängt\n", len(attached))
	state := map[int]*entry{}
	initDone := map[int]bool{}
	deadline := time.Now().Add(time.Duration(*secs) * time.Second)
	t0 := time.Now()
	stops := 0
	events := 0
	fdCount := map[uint64]int{}

	for time.Now().Before(deadline) {
		var ws unix.WaitStatus
		tid, err := unix.Wait4(-1, &ws, unix.WALL|unix.WNOHANG, nil)
		if err != nil || tid == 0 {
			time.Sleep(200 * time.Microsecond)
			continue
		}
		events++
		if events <= 8 { fmt.Printf("# ev tid=%d status=%#x stopped=%v sig=%d\n", tid, uint32(ws), ws.Stopped(), ws.StopSignal()) }
		if ws.Exited() || ws.Signaled() {
			delete(attached, tid)
			continue
		}
		if !ws.Stopped() {
			continue
		}
		sig := ws.StopSignal()
		inject := 0
		if !initDone[tid] {
			initDone[tid] = true
			unix.PtraceSetOptions(tid, unix.PTRACE_O_TRACESYSGOOD)
		} else if sig == unix.SIGTRAP|0x80 {
			var regs unix.PtraceRegsArm64
			if err := unix.PtraceGetRegSetArm64(tid, 1, &regs); err == nil {
				st := state[tid]
				isEntry := regs.Regs[7] == 0
				stops++
				if isEntry && (regs.Regs[8] >= 63 && regs.Regs[8] <= 68) { fdCount[regs.Regs[0]]++ }
				if isEntry {
					st = &entry{nr: regs.Regs[8], fd: regs.Regs[0], buf: regs.Regs[1], cnt: regs.Regs[2], in: true}
					state[tid] = st
				} else if st != nil && st.in {
					st.in = false
					ret := int64(regs.Regs[0])
					if int(st.fd) == fd && ret > 0 {
						dir := ""
						switch st.nr {
						case sysRead, sysPread:
							dir = "RX"
						case sysWrite, sysPwrite:
							dir = "TX"
						case sysReadv, sysWritev:
							dir = "V?"
						}
						if dir != "" && dir != "V?" {
							n := int(ret)
							if n > 4096 {
								n = 4096
							}
							b := make([]byte, n)
							unix.PtracePeekData(tid, uintptr(st.buf), b)
							fmt.Printf("%8.3f %s %3d %s\n", time.Since(t0).Seconds(), dir, ret, strings.ToUpper(hex.EncodeToString(b)))
						} else if dir == "V?" {
							fmt.Printf("%8.3f VEC nr=%d ret=%d\n", time.Since(t0).Seconds(), st.nr, ret)
						}
					}
				}
			}
		} else if sig == unix.SIGTRAP || sig == unix.SIGSTOP {
			// group-stop/interrupt: nicht weiterreichen
		} else {
			inject = int(sig)
		}
		if err := unix.PtraceSyscall(tid, inject); err != nil && events <= 8 { fmt.Println("# syscall err", err) }
	}
	// sauber lösen
	for tid := range attached {
		unix.PtraceInterrupt(tid)
	}
	time.Sleep(50 * time.Millisecond)
	for i := 0; i < 200 && len(attached) > 0; i++ {
		var ws unix.WaitStatus
		tid, err := unix.Wait4(-1, &ws, unix.WALL|unix.WNOHANG, nil)
		if err != nil || tid == 0 {
			time.Sleep(5 * time.Millisecond)
			continue
		}
		if ws.Stopped() {
			if unix.PtraceDetach(tid) == nil {
				delete(attached, tid)
			}
		} else {
			delete(attached, tid)
		}
	}
	for tid := range attached {
		unix.PtraceDetach(tid)
	}
	fmt.Println("# gelöst; events:", events, "syscall-stops:", stops, "read/write je fd:", fdCount)
}
