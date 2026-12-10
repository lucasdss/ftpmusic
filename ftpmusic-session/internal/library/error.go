package library

import "fmt"

const (
	codeUploadDisabled  = "uploadDisabled"
	codeInvalidFilename = "invalidFilename"
	codeInvalidUsername = "invalidUsername"
	codeUnsupported     = "unsupportedMediaType"
	codeFileTooLarge    = "fileTooLarge"
	codePipelineFailed  = "pipelineFailed"
	codePrivateMissing  = "privateLibraryNotProvisioned"
	codeCrossDevice     = "crossDeviceLink"
	codeNotFound        = "notFound"
	codeMisconfigured   = "misconfigured"
)

// Error is a library failure with an HTTP status and a stable code.
type Error struct {
	Code   string
	Step   string
	Status int
	Err    error
}

func (e *Error) Error() string {
	switch {
	case e == nil:
		return ""
	case e.Err != nil && e.Step != "":
		return fmt.Sprintf("%s (%s): %v", e.Code, e.Step, e.Err)
	case e.Err != nil:
		return fmt.Sprintf("%s: %v", e.Code, e.Err)
	case e.Step != "":
		return e.Code + ": " + e.Step
	default:
		return e.Code
	}
}

func (e *Error) Unwrap() error {
	if e == nil {
		return nil
	}
	return e.Err
}

func coded(code string, status int, err error) *Error {
	return &Error{Code: code, Status: status, Err: err}
}

func stepFailed(step string, err error) *Error {
	return &Error{Code: codePipelineFailed, Step: step, Status: 422, Err: err}
}

func mediaRejected(err error) *Error {
	return &Error{Code: codeUnsupported, Status: 400, Err: err}
}
