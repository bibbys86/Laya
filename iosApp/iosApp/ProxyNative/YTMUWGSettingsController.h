#import <UIKit/UIKit.h>

// Settings, profile import and diagnostics for the app-local WireGuard tunnel.
// Opened from YTMusicUltimate settings when the tweak is built with WIREGUARD=1.
@interface YTMUWGSettingsController : UITableViewController <UIDocumentPickerDelegate, NSURLSessionDelegate>
@property (nonatomic, copy, nullable) NSArray<NSString *> * _Nullable (^parseServerAddress)(NSString * _Nonnull address);
@property (nonatomic, copy, nullable) NSNumber *requestedCatalogOnly;
@property (nonatomic) BOOL openDiagnostics;
@property (nonatomic, copy, nullable) void (^didEnableListsOnly)(void);
@end
