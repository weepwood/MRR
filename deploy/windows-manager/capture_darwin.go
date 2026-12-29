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
 NSString *name=@[@"run",@"settings",@"change",@"confirm",@"hold",@"backup",@"tools",@"overview",@"alarm",@"scan",@"alerts",@"storage",@"shift",@"report",@"watch",@"exercise",@"popup",@"offline",@"setup",@"enable",@"config",@"ports",@"suggestion",@"duplicate",@"editor",@"records",@"results",@"actions",@"calendar",@"scenes",@"session",@"inspect",@"blank",@"failure",@"todos",@"fresh",@"preflight",@"daily",@"dailyOK",@"client",@"peer",@"alarmPeer",@"recoverPeer",@"vaultSetup",@"vaultOK",@"vaultGap",@"singleCheck",@"singleGrant",@"singleOK",@"singleSetup",@"singleBackup"][index];
 [w takeSnapshotWithConfiguration:nil completionHandler:^(NSImage *img, NSError *error){
  if(!img){fprintf(stderr,"snapshot failed\n");exit(31);}
  NSBitmapImageRep *rep=[NSBitmapImageRep imageRepWithData:img.TIFFRepresentation];
  NSData *png=[rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
  if(![png writeToFile:[path stringByAppendingPathComponent:[name stringByAppendingString:@".png"]] atomically:YES])exit(32);
  if(index==50)exit(0);
  NSString *cmd=@[
    @"document.querySelector('nav [data-page=config]').click()",
    @"document.querySelector('.changePortBtn').click()",
    @"(()=>{const s=document.querySelector('#p0');s.value='8080';s.dispatchEvent(new Event('input'));setTimeout(()=>document.querySelector('.portsChange .primary').click(),450)})()",
    @"document.querySelector('.portsChange .primary').click()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=dbdemo]').click(),50)})()",
    @"document.querySelector('.moreTools').click()",
    @"(()=>{document.querySelector('.toolGrid').close();document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=duty]').click(),50);setTimeout(()=>document.querySelector('.toolGrid [data-page=duty]').click(),200)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heroTop .btn').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=scan]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=alerts]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=storage]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=shift]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .btn').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.toolGrid [data-page=watch]').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .primary').click()})()",
    @"(()=>{document.querySelector('dialog[open] .desk .primary').click();setTimeout(()=>document.querySelector('dialog[open] .desk .primary').click(),250)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=offline]').click(),50)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=setup]').click(),50)})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('.duty .heading .primary').click()})()",
    @"(()=>{document.querySelector('dialog[open] .close')?.click();document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=configuration]').click(),50)})()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=ports]').click(),50)})()",
    @"(()=>{document.querySelector('.portState button').click()})()",
    @"(()=>{const s=document.querySelector('#p1');s.value='8080';s.dispatchEvent(new Event('input'))})()",
    @"(()=>{const s=document.querySelector('#p1');s.value='28045';s.dispatchEvent(new Event('input'));document.querySelector('.picker .row button:last-child').click();setTimeout(()=>document.querySelector('.deploy .bottom .primary').click(),550)})()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=running]').click(),50);setTimeout(()=>document.querySelector('.toolGrid [data-page=logs]').click(),250)})()",
    @"document.querySelector('.resultPicker').click()",
    @"(()=>{document.querySelector('.resultPicker').click();document.querySelector('.kindPicker').click()})()",
    @"(()=>{document.querySelector('.kindPicker').click();document.querySelector('.dateTrigger').click()})()",
    @"(()=>{document.querySelector('.dateTrigger').click();document.querySelector('#scene').click()})()",
    @"(()=>{document.querySelector('#scene').click();document.querySelector('#record-tab-1').click()})()",
    @"document.querySelector('.toolGrid [data-page=diagnostics]').click()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=blank]').click(),50);setTimeout(()=>document.querySelector('.soloRun .heading button:last-child').click(),230)})()",
    @"document.querySelector('nav [data-page=run]').click()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=duty]').click(),50)})()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=fresh]').click(),50)})()",
    @"document.querySelector('.picker .row button:last-child').click()",
    @"(()=>{document.querySelector('#scene').click();setTimeout(()=>document.querySelector('[data-value=dbdemo]').click(),50);setTimeout(()=>document.querySelector('.dailyLink').click(),240);setTimeout(()=>document.querySelector('#rolling').click(),400)})()",
    @"(()=>{document.querySelector('.planPanel .primary').click();setTimeout(()=>document.querySelector('.planPanel dialog .primary').click(),120);setTimeout(()=>document.querySelector('.planPanel .split button').click(),400)})()",
    @"(()=>{document.querySelector('.clientLink').click();setTimeout(()=>document.querySelector('.planPanel .inputs button').click(),150)})()",
    @"(()=>{document.querySelector('.reminders .primary').click();setTimeout(()=>document.querySelector('.planPanel dialog .primary').click(),100)})()",
    @"document.querySelector('.planPanel article:nth-last-of-type(2) button').click()",
    @"document.querySelector('.planPanel article:nth-last-of-type(2) button:last-child').click()",
    @"(()=>{document.querySelector('nav [data-page=archives]').click();setTimeout(()=>document.querySelector('.vaultLink').click(),110);setTimeout(()=>document.querySelector('.vault .buttons button').click(),290)})()",
    @"(()=>{document.querySelector('.vault .buttons .primary').click();setTimeout(()=>document.querySelector('.vault dialog .primary').click(),140)})()",
    @"document.querySelector('.vault .vfoot .btn').click()",
    @"(()=>{document.querySelector('nav [data-page=config]').click();setTimeout(()=>document.querySelector('.singleLink').click(),140);setTimeout(()=>document.querySelector('.checkDB').click(),380)})()",
    @"document.querySelector('.single .authorize').click()",
    @"document.querySelector('.single dialog .primary').click()",
    @"(()=>{document.querySelector('.single .backup').click();setTimeout(()=>document.querySelector('#vaultRetain').click(),160);setTimeout(()=>document.querySelector('.vault .buttons button').click(),400)})()",
    @"(()=>{document.querySelector('.vault .buttons .primary').click();setTimeout(()=>document.querySelector('.vault dialog .primary').click(),130)})()"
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
			time.Sleep(85 * time.Second)
			os.Exit(34)
		}()
	}
}
