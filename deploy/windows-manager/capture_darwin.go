//go:build previewcapture && darwin

package main

/*
#cgo CFLAGS: -x objective-c -fblocks
#cgo LDFLAGS: -framework Cocoa -framework WebKit
#import <Cocoa/Cocoa.h>
#import <WebKit/WebKit.h>
static WKWebView *web(NSView *v) {
 if ([v isKindOfClass:WKWebView.class]) return (WKWebView *)v;
 for (NSView *c in v.subviews) {WKWebView *w=web(c); if (w) return w;}
 return nil;
}
static void saveView(WKWebView *w, NSString *path,int index) {
 NSString *name=@[@"run",@"settings",@"change",@"confirm",@"hold",@"backup",@"tools",@"overview",@"alarm",@"scan",@"alerts",@"storage",@"shift",@"report",@"watch",@"exercise",@"popup",@"offline",@"setup",@"enable",@"config",@"ports",@"suggestion",@"duplicate",@"editor"][index];
 [w takeSnapshotWithConfiguration:nil completionHandler:^(NSImage *img, NSError *error){
  if(!img){fprintf(stderr,"snapshot failed\n");exit(31);}
  NSBitmapImageRep *rep=[NSBitmapImageRep imageRepWithData:img.TIFFRepresentation];
  NSData *png=[rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
  if(![png writeToFile:[path stringByAppendingPathComponent:[name stringByAppendingString:@".png"]] atomically:YES])exit(32);
  if(index==24)exit(0);
  NSString *cmd=@[
    @"document.querySelector('nav [data-page=config]').click()",
    @"document.querySelector('.changePortBtn').click()",
    @"(()=>{const s=document.querySelector('#p0');s.value='8080';s.dispatchEvent(new Event('input'));setTimeout(()=>document.querySelector('.portsChange .primary').click(),450)})()",
    @"document.querySelector('.portsChange .primary').click()",
    @"(()=>{const s=document.querySelector('#scene');s.value='dbdemo';s.dispatchEvent(new Event('change'))})()",
    @"document.querySelector('.moreTools').click()",
    @"(()=>{document.querySelector('.toolGrid').close();const s=document.querySelector('#scene');s.value='duty';s.dispatchEvent(new Event('change'));setTimeout(()=>document.querySelector('.toolGrid [data-page=duty]').click(),200)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heroTop .btn').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=scan]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=alerts]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=storage]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=shift]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .btn').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=watch]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .primary').click()})()",
    @"(()=>{document.querySelector('dialog[open] .desk .primary').click();setTimeout(()=>document.querySelector('dialog[open] .desk .primary').click(),250)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='offline';s.dispatchEvent(new Event('change'))})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='setup';s.dispatchEvent(new Event('change'))})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .primary').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();const s=document.querySelector('#scene');s.value='configuration';s.dispatchEvent(new Event('change'))})()",
    @"(()=>{const s=document.querySelector('#scene');s.value='ports';s.dispatchEvent(new Event('change'))})()",
    @"(()=>{document.querySelector('.portState button').click()})()",
    @"(()=>{const s=document.querySelector('#p1');s.value='8080';s.dispatchEvent(new Event('input'))})()",
    @"(()=>{const s=document.querySelector('#p1');s.value='28045';s.dispatchEvent(new Event('input'));document.querySelector('.picker .row button:last-child').click();setTimeout(()=>document.querySelector('.deploy .bottom .primary').click(),550)})()"
  ][index];
  [w evaluateJavaScript:cmd completionHandler:^(id res,NSError *err){
   if(err){fprintf(stderr,"snapshot action %d failed\n",index);exit(35);}
   dispatch_after(dispatch_time(DISPATCH_TIME_NOW,(index==3?1800:950)*NSEC_PER_MSEC),dispatch_get_main_queue(),^{saveView(w,path,index+1);});
  }];
 }];
}
static void ownWindow(const char *outPath){
 NSString *path=[[NSString alloc]initWithUTF8String:outPath];
 dispatch_async(dispatch_get_main_queue(),^{
  for (NSWindow *window in NSApp.windows){
   WKWebView *w=web(window.contentView);
   if(w){
    [w evaluateJavaScript:@"[document.documentElement.dataset.ready, document.querySelector('h1')?.innerText || document.body.innerText.slice(0,60)].join('/')" completionHandler:^(id res,NSError *err){fprintf(stderr,"MRR View: %s\n",[[res description]UTF8String]);saveView(w,path,0);}];
    return;
   }
  }
  exit(33);
 });
}
*/
import "C"
import (
	"os"
	"time"
)

func init() {
	if path := os.Getenv("MRR_TEST_CAPTURE"); path != "" {
		go func() {
			time.Sleep(3 * time.Second)
			C.ownWindow(C.CString(path))
			time.Sleep(50 * time.Second)
			os.Exit(34)
		}()
	}
}
