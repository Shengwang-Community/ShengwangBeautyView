//
//  MainViewController.swift
//  BeautyView
//
//  Created by HeZhengQing on 2026/1/23.
//

import UIKit

/// Main view controller
/// Provides entry point to beauty feature demo
class MainViewController: UIViewController {
    
    // MARK: - Constants
    
    private let sandboxSubpath = "AgoraBeautyMaterial.bundle"
    private let hashStorageKey = "com.agora.beauty.resource.sha256"
    
    // MARK: - Properties
    
    private var permissionHelper: PermissionHelper!
    private let faceAuthenticitySwitch: UISwitch = {
        let control = UISwitch()
        control.isOn = true
        return control
    }()
    private let showLandmarkSwitch = UISwitch()
    
    private lazy var startPreviewButton: UIButton = {
        let button = UIButton(type: .system)
        button.setTitle(NSLocalizedString("Start Preview", comment: ""), for: .normal)
        button.titleLabel?.font = .systemFont(ofSize: 18, weight: .semibold)
        button.backgroundColor = .systemBlue
        button.setTitleColor(.white, for: .normal)
        button.layer.cornerRadius = 8
        button.addTarget(self, action: #selector(startPreviewButtonTapped), for: .touchUpInside)
        return button
    }()

    private lazy var detectorControl: UISegmentedControl = {
        let control = UISegmentedControl(items: ["v2", "v1"])
        control.selectedSegmentIndex = 0
        control.addTarget(self, action: #selector(detectorControlChanged), for: .valueChanged)
        return control
    }()
    
    // MARK: - Lifecycle
    
    override func viewDidLoad() {
        super.viewDidLoad()
        title = NSLocalizedString("Beauty View Example", comment: "")
        navigationController?.navigationBar.prefersLargeTitles = false
        
        setupUI()
        setupPermissionHelper()
        prepareBeautyResourcesInBackground()
    }
    
    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        navigationController?.navigationBar.restoreDefaultStyle()
    }
    
    // MARK: - Setup Methods
    
    private func setupUI() {
        view.backgroundColor = .systemBackground
        
        let options = UIStackView(arrangedSubviews: [
            detectorControl,
            makeSwitchRow(titleKey: "face_authenticity_switch", control: faceAuthenticitySwitch),
            makeSwitchRow(titleKey: "show_landmark_switch", control: showLandmarkSwitch),
            startPreviewButton
        ])
        options.axis = .vertical
        options.spacing = 16
        view.addSubview(options)
        options.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            options.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor),
            options.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 40),
            options.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -40),
            startPreviewButton.heightAnchor.constraint(equalToConstant: 50)
        ])
    }

    private func makeSwitchRow(titleKey: String, control: UISwitch) -> UIStackView {
        let label = UILabel()
        label.text = NSLocalizedString(titleKey, comment: "")
        label.numberOfLines = 0
        let row = UIStackView(arrangedSubviews: [label, control])
        row.alignment = .center
        row.spacing = 12
        return row
    }
    
    private func setupPermissionHelper() {
        permissionHelper = PermissionHelper(viewController: self)
    }
    
    // MARK: - Actions
    
    @objc private func startPreviewButtonTapped() {
        permissionHelper.checkCameraAndMicPerms(
            granted: { [weak self] in
                self?.navigateToBeautyExample()
            },
            unGranted: { [weak self] in
                self?.showAlert(
                    title: "Permission Required",
                    message: "Camera and microphone permissions are required to use beauty features"
                )
            },
            force: false
        )
    }

    @objc private func detectorControlChanged() {
        let name = detectorControl.selectedSegmentIndex == 0 ? "v2 external" : "v1 embedded"
        print("[Beauty] Selected face chain: \(name)")
    }
    
    private func navigateToBeautyExample() {
        guard let beautyMaterialPath = getSandboxPath() else {
            showAlert(title: "Error", message: "Unable to get beauty resource path")
            return
        }
        
        let beautyExampleVC = ExampleViewController(
            beautyMaterialPath: beautyMaterialPath,
            useV2Detector: detectorControl.selectedSegmentIndex == 0,
            enableFaceAuthenticity: faceAuthenticitySwitch.isOn,
            showLandmark: showLandmarkSwitch.isOn
        )
        navigationController?.pushViewController(beautyExampleVC, animated: true)
    }
    
    private func showAlert(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default))
        present(alert, animated: true)
    }
    
    // MARK: - Beauty Resource Management
    
    private func prepareBeautyResourcesInBackground() {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.prepareBeautyResources()
        }
    }
}

// MARK: - Beauty Resource Management

private extension MainViewController {
    func prepareBeautyResources() {
        guard let bundlePath = Bundle.main.path(forResource: "AgoraBeautyMaterial", ofType: "bundle") else {
            print("[Beauty] Bundle not found in app resources")
            return
        }

        guard let sandboxPath = getSandboxPath() else {
            print("[Beauty] Unable to determine sandbox path")
            return
        }

        if shouldUpdateResources(bundlePath: bundlePath, sandboxPath: sandboxPath) {
            copyResources(from: bundlePath, to: sandboxPath)
        } else {
            print("[Beauty] Resources up to date")
        }
    }

    func shouldUpdateResources(bundlePath: String, sandboxPath: String) -> Bool {
        guard FileManager.default.fileExists(atPath: sandboxPath) else {
            return true
        }

        guard let md5FilePath = Bundle.main.path(forResource: "bundle", ofType: "md5"),
              let bundleMd5 = try? String(contentsOfFile: md5FilePath, encoding: .utf8)
                .trimmingCharacters(in: .whitespacesAndNewlines) else {
            print("[Beauty] bundle.md5 not found, will re-copy resources")
            return true
        }

        let storedMd5 = UserDefaults.standard.string(forKey: hashStorageKey)
        print("[Beauty] MD5 check - bundleMd5: \(bundleMd5), storedMd5: \(storedMd5 ?? "nil")")
        return storedMd5 != bundleMd5
    }

    func copyResources(from sourcePath: String, to destinationPath: String) {
        let startTime = CFAbsoluteTimeGetCurrent()
        let fileManager = FileManager.default

        if fileManager.fileExists(atPath: destinationPath) {
            try? fileManager.removeItem(atPath: destinationPath)
        }

        do {
            let destinationURL = URL(fileURLWithPath: destinationPath)
            try fileManager.createDirectory(at: destinationURL.deletingLastPathComponent(), withIntermediateDirectories: true)
            try fileManager.copyItem(atPath: sourcePath, toPath: destinationPath)

            if let md5FilePath = Bundle.main.path(forResource: "bundle", ofType: "md5"),
               let bundleMd5 = try? String(contentsOfFile: md5FilePath, encoding: .utf8)
                .trimmingCharacters(in: .whitespacesAndNewlines) {
                UserDefaults.standard.set(bundleMd5, forKey: hashStorageKey)
            }

            let elapsed = CFAbsoluteTimeGetCurrent() - startTime
            print("[Beauty] Resources copied in \(String(format: "%.2f", elapsed))s")
        } catch {
            print("[Beauty] Copy failed: \(error.localizedDescription)")
        }
    }

    func getSandboxPath() -> String? {
        let base: URL?
        if let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            base = appSupport
        } else if let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            base = caches
        } else {
            return nil
        }
        
        let sandboxURL = base!.appendingPathComponent(sandboxSubpath)
        return sandboxURL.path
    }
}
