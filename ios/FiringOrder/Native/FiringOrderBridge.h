#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

@interface FiringOrderBridge : NSObject

+ (instancetype)shared;

- (void)initializeEngine;
- (void)releaseEngine;
- (BOOL)startAudio;
- (void)stopAudio;
- (int)engineCount;
- (NSString *)engineInfoAtIndex:(int)index;
- (void)selectEngine:(int)index;
- (void)setEcoMode:(BOOL)enabled;
- (void)setThrottle:(double)throttle brake:(double)brake clutch:(double)clutch;
- (void)shift:(int)dir;
- (void)toggleIgnition;
- (void)coldStart;
- (void)setAutoDrive:(BOOL)enabled;
- (void)setAutoGearbox:(BOOL)enabled;
- (void)setTractionControl:(BOOL)enabled;
- (void)setMic:(int)mic;
- (void)setVolume:(double)volume;
- (BOOL)startRecordingToPath:(NSString *)path;
- (BOOL)stopRecording;
- (void)pollTelemetryDoubles:(double *)outDoubles count:(int)dCount ints:(int32_t *)outInts count:(int)iCount;

@end

NS_ASSUME_NONNULL_END
