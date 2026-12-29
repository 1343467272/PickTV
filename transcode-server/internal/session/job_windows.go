//go:build windows

package session

import (
	"log"
	"os/exec"
	"sync"
	"syscall"
	"unsafe"
)

// The encoder runs in a job object that is killed when this process goes away.
//
// Without it, a server that is force-killed (or crashes) leaves its ffmpeg children behind. That was
// harmless while the encoder wrote to files, but it writes to a pipe now: an orphan with nobody
// reading would block forever holding the memory it had already produced, so the host would slowly
// fill up with dead processes. Measured on this machine: 68 such leftovers after a few forced
// restarts during development.
const (
	jobObjectExtendedLimitInformation = 9
	jobObjectLimitKillOnJobClose      = 0x2000

	// PROCESS_SET_QUOTA | PROCESS_TERMINATE, the rights AssignProcessToJobObject needs (the syscall
	// package does not export these).
	processSetQuota       = 0x0100
	processTerminate      = 0x0001
	jobAssignAccessRights = processSetQuota | processTerminate
)

var (
	kernel32                 = syscall.NewLazyDLL("kernel32.dll")
	procCreateJobObjectW     = kernel32.NewProc("CreateJobObjectW")
	procSetInformationJobObj = kernel32.NewProc("SetInformationJobObject")
	procAssignProcessToJob   = kernel32.NewProc("AssignProcessToJobObject")

	jobOnce sync.Once
	job     uintptr
)

type jobBasicLimitInformation struct {
	PerProcessUserTimeLimit int64
	PerJobUserTimeLimit     int64
	LimitFlags              uint32
	MinimumWorkingSetSize   uintptr
	MaximumWorkingSetSize   uintptr
	ActiveProcessLimit      uint32
	Affinity                uintptr
	PriorityClass           uint32
	SchedulingClass         uint32
}

type jobIOCounters struct {
	ReadOperationCount  uint64
	WriteOperationCount uint64
	OtherOperationCount uint64
	ReadTransferCount   uint64
	WriteTransferCount  uint64
	OtherTransferCount  uint64
}

type jobExtendedLimitInformation struct {
	BasicLimitInformation jobBasicLimitInformation
	IoInfo                jobIOCounters
	ProcessMemoryLimit    uintptr
	JobMemoryLimit        uintptr
	PeakProcessMemoryUsed uintptr
	PeakJobMemoryUsed     uintptr
}

// attachToJob binds the encoder to the kill-on-close job. Best effort: if the job cannot be created
// or the process cannot be assigned, the encoder still runs, only without the safety net.
func attachToJob(cmd *exec.Cmd) {
	if cmd == nil || cmd.Process == nil {
		return
	}
	jobOnce.Do(func() {
		handle, _, callErr := procCreateJobObjectW.Call(0, 0)
		if handle == 0 {
			log.Printf("job object unavailable, encoders will not be cleaned up automatically: %v", callErr)
			return
		}
		info := jobExtendedLimitInformation{}
		info.BasicLimitInformation.LimitFlags = jobObjectLimitKillOnJobClose
		ok, _, callErr := procSetInformationJobObj.Call(handle, jobObjectExtendedLimitInformation,
			uintptr(unsafe.Pointer(&info)), unsafe.Sizeof(info))
		if ok == 0 {
			log.Printf("job object limit rejected, encoders will not be cleaned up automatically: %v", callErr)
			return
		}
		job = handle
	})
	if job == 0 {
		return
	}

	process, err := syscall.OpenProcess(jobAssignAccessRights, false, uint32(cmd.Process.Pid))
	if err != nil {
		log.Printf("cannot open the encoder process to bind it: %v", err)
		return
	}
	defer syscall.CloseHandle(process)
	if ok, _, callErr := procAssignProcessToJob.Call(job, uintptr(process)); ok == 0 {
		log.Printf("cannot bind the encoder to the job: %v", callErr)
	}
}
