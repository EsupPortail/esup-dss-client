/**
 * © Nowina Solutions, 2015-2016
 *
 * Concédée sous licence EUPL, version 1.1 ou – dès leur approbation par la Commission européenne - versions ultérieures de l’EUPL (la «Licence»).
 * Vous ne pouvez utiliser la présente œuvre que conformément à la Licence.
 * Vous pouvez obtenir une copie de la Licence à l’adresse suivante:
 *
 * http://ec.europa.eu/idabc/eupl5
 *
 * Sauf obligation légale ou contractuelle écrite, le logiciel distribué sous la Licence est distribué «en l’état»,
 * SANS GARANTIES OU CONDITIONS QUELLES QU’ELLES SOIENT, expresses ou implicites.
 * Consultez la Licence pour les autorisations et les restrictions linguistiques spécifiques relevant de la Licence.
 */
package org.esupportail.esupdssclient.opensc;

import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.enumerations.SignatureAlgorithm;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.Digest;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import eu.europa.esig.dss.token.PasswordInputCallback;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.api.flow.FutureOperationInvocation;
import org.esupportail.esupdssclient.api.flow.NoOpFutureOperationInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Product adapter for {@link OpenSC}.
 *
 * @author David Lemaignent (david.lemaignent@univ-rouen.fr)
 */
public class OpenSCProductAdapter implements ProductAdapter {

	private static final Logger logger = LoggerFactory.getLogger(OpenSCProductAdapter.class);

	public OpenSCProductAdapter() {
		super();
	}

	@Override
	public SignatureTokenConnection connect(EsupDSSClientAPI api, Product product, PasswordInputCallback callback) {
		return new OpenSCTokenProxy(callback);
	}

    public void publishPinStatus(SignatureTokenConnection signatureTokenConnection, DSSPrivateKeyEntry key) {
        if (signatureTokenConnection instanceof OpenSCTokenProxy) {
            ((OpenSCTokenProxy) signatureTokenConnection).publishPinStatus(key);
        }
    }

	@Override
	public boolean accept(Product product) {
		return (product instanceof OpenSC);
	}

	@Override
	public String getLabel(EsupDSSClientAPI api, Product product, PasswordInputCallback callback) {
		return product.getLabel();
	}

	@Override
	public String getLabel(EsupDSSClientAPI api, Product product, PasswordInputCallback callback, MessageDisplayCallback messageCallback) {
		throw new IllegalStateException("This product adapter does not support message display callback.");
	}

	@Override
	public boolean supportMessageDisplayCallback(Product product) {
		return false;
	}

	@Override
	public SignatureTokenConnection connect(EsupDSSClientAPI api, Product product, PasswordInputCallback callback, MessageDisplayCallback messageCallback) {
		throw new IllegalStateException("This product adapter does not support message display callback.");
	}

	@Override
	public boolean canReturnIdentityInfo(Product product) {
		return false;
	}

	@Override
	public GetIdentityInfoResponse getIdentityInfo(SignatureTokenConnection token) {
		throw new IllegalStateException("This product adapter cannot return identity information.");
	}

	@Override
	public boolean supportCertificateFilter(Product product) {
		return true;
	}

	@Override
	public List<DSSPrivateKeyEntry> getKeys(SignatureTokenConnection token, CertificateFilter certificateFilter) {
		throw new IllegalStateException("This product adapter does not support certificate filter.");
	}

	@Override
	public boolean canReturnSuportedDigestAlgorithms(Product product) {
		return false;
	}

	@Override
	public List<DigestAlgorithm> getSupportedDigestAlgorithms(Product product) {
		throw new IllegalStateException("This product adapter cannot return list of supported digest algorithms.");
	}

	@Override
	public DigestAlgorithm getPreferredDigestAlgorithm(Product product) {
		throw new IllegalStateException("This product adapter cannot return list of supported digest algorithms.");
	}

	@Override
	public FutureOperationInvocation<Product> getConfigurationOperation(EsupDSSClientAPI api, Product product) {
		return new NoOpFutureOperationInvocation<Product>(product);
	}

	@Override
	public FutureOperationInvocation<Boolean> getSaveOperation(EsupDSSClientAPI api, Product product) {
		return new NoOpFutureOperationInvocation<Boolean>(true);
	}

	@Override
	public SystrayMenuItem getExtensionSystrayMenuItem() {
		return null;
	}

	@Override
	public List<Product> detectProducts() {
		final List<Product> products = new ArrayList<>();
		String version = null;
		boolean enabled = false;
		OpenSCSignatureToken token = new OpenSCSignatureToken(null);
		try {
			byte[] output = token.launchProcess("opensc-tool -i");
			String outputStr = new String(output).trim();
			// opensc-tool -i renvoie plusieurs lignes, la première contient la version
			// OpenSC 0.26.1 [gcc  14.2.0]
			version = outputStr.split("\n")[0].trim();
			enabled = true;
			logger.info("OpenSC detected via opensc-tool: {}", version);
		} catch (Exception e) {
			logger.warn("OpenSC not detected: opensc-tool failed. Error: {}", e.getMessage());
		}
		products.add(new OpenSC(version, enabled));
		return products;
	}

	static class OpenSCTokenProxy implements SignatureTokenConnection {

		private SignatureTokenConnection keyConnection;
		private SignatureTokenConnection authenticatedConnection;
		private KeyStore.PasswordProtection authenticatedPassword;
		private final PasswordInputCallback callback;
		private java.util.concurrent.ExecutorService pinStatusExecutorService;
		private java.util.concurrent.Future<?> pinStatusFuture;
		private long pinStatusGeneration;
		private int failedPinAttempts;
		private final Function<KeyStore.PasswordProtection, SignatureTokenConnection> tokenFactory;

		public OpenSCTokenProxy(PasswordInputCallback callback) {
			this(callback, OpenSCSignatureToken::new);
		}

		OpenSCTokenProxy(PasswordInputCallback callback,
				Function<KeyStore.PasswordProtection, SignatureTokenConnection> tokenFactory) {
			this.callback = callback;
			this.tokenFactory = tokenFactory;
		}

		private void initSignatureTokenConnection() {
			if (keyConnection == null) {
				keyConnection = tokenFactory.apply(null);
			}
		}

		private void initSignatureTokenConnectionPassword() {
			if (authenticatedConnection != null) {
				return;
			}
			char[] password = callback.getPassword();
			cancelPinStatusRead();
			KeyStore.PasswordProtection passwordProtection = null;
			try {
				passwordProtection = new KeyStore.PasswordProtection(password);
				authenticatedConnection = tokenFactory.apply(passwordProtection);
				authenticatedPassword = passwordProtection;
			} catch (RuntimeException e) {
				destroyPassword(passwordProtection);
				throw e;
			} finally {
				if (password != null) {
					Arrays.fill(password, '\0');
				}
			}
		}

		@Override
		public void close() {
			failedPinAttempts = 0;
			if (callback instanceof EsupDSSClientPasswordInputCallback) {
				((EsupDSSClientPasswordInputCallback) callback).resetPinError();
			}
			cancelPinStatusRead();
			if (pinStatusExecutorService != null) {
				pinStatusExecutorService.shutdownNow();
			}
			SignatureTokenConnection keys = keyConnection;
			SignatureTokenConnection authenticated = authenticatedConnection;
			KeyStore.PasswordProtection password = authenticatedPassword;
			keyConnection = null;
			authenticatedConnection = null;
			authenticatedPassword = null;
			try {
				if (keys != null) {
					keys.close();
				}
			} finally {
				try {
					if (authenticated != null && authenticated != keys) {
						authenticated.close();
					}
				} finally {
					destroyPassword(password);
				}
			}
		}

		private synchronized void publishPinStatus(DSSPrivateKeyEntry key) {
			if (!(callback instanceof EsupDSSClientPasswordInputCallback)
					|| !(keyConnection instanceof OpenSCSignatureToken)) {
				return;
			}
			cancelPinStatusRead();
			if (pinStatusExecutorService == null || pinStatusExecutorService.isShutdown()) {
				pinStatusExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
					Thread thread = new Thread(task, "signing-pin-status");
					thread.setDaemon(true);
					return thread;
				});
			}
			long generation = pinStatusGeneration;
			OpenSCSignatureToken token = (OpenSCSignatureToken) keyConnection;
			pinStatusFuture = pinStatusExecutorService.submit(() -> {
				PinStatus status = token.readPinStatus(key);
				synchronized (this) {
					if (generation == pinStatusGeneration && !Thread.currentThread().isInterrupted()) {
						((EsupDSSClientPasswordInputCallback) callback).setPinStatus(status);
					}
				}
			});
		}

		private synchronized void cancelPinStatusRead() {
			pinStatusGeneration++;
			if (pinStatusFuture != null) {
				pinStatusFuture.cancel(true);
			}
			if (keyConnection instanceof OpenSCSignatureToken) {
				((OpenSCSignatureToken) keyConnection).cancelPinStatusRead();
			}
		}

		private void destroyPassword(KeyStore.PasswordProtection password) {
			if (password != null) {
				try {
					password.destroy();
				} catch (Exception e) {
					logger.warn("Unable to clear OpenSC password protection", e);
				}
			}
		}

		@Override
		public List<DSSPrivateKeyEntry> getKeys() throws DSSException {
			initSignatureTokenConnection();
			return keyConnection.getKeys();
		}

		private SignatureValue signWithPinRetry(DSSPrivateKeyEntry key,
				Function<SignatureTokenConnection, SignatureValue> signing) {
			if (authenticatedConnection == null) {
				publishPinStatus(key);
			}
			while (true) {
				try {
					initSignatureTokenConnectionPassword();
					return signing.apply(authenticatedConnection);
				} catch (RuntimeException e) {
					boolean incorrect = hasPinError(e, "CKR_PIN_INCORRECT");
					boolean locked = hasPinError(e, "CKR_PIN_LOCKED");
					if (!incorrect && !locked) {
						throw e;
					}
					if (incorrect) {
						failedPinAttempts++;
					}
					clearAuthentication();
					cancelPinStatusRead();
					PinStatus status = new PinStatus(null, PinStatus.State.UNKNOWN);
					if (keyConnection instanceof OpenSCSignatureToken) {
						status = ((OpenSCSignatureToken) keyConnection).readPinStatus(key);
					}
					if (status == null) {
						status = new PinStatus(null, PinStatus.State.UNKNOWN);
					}
					if (callback instanceof EsupDSSClientPasswordInputCallback) {
						((EsupDSSClientPasswordInputCallback) callback).setPinStatus(status);
					}
					if (locked || status.getState() == PinStatus.State.LOCKED
							|| Integer.valueOf(0).equals(status.getRemaining())) {
						throw new PinRetryException("signing.pin.locked", e);
					}
					if (failedPinAttempts >= 2 && (Integer.valueOf(1).equals(status.getRemaining())
							|| status.getState() == PinStatus.State.FINAL_TRY)) {
						throw new PinRetryException("signing.pin.too_many", e);
					}
					if (status.getRemaining() == null && status.getState() == PinStatus.State.UNKNOWN) {
						throw new PinRetryException("signing.pin.status_unavailable", e);
					}
					if (!(callback instanceof EsupDSSClientPasswordInputCallback)
							|| !((EsupDSSClientPasswordInputCallback) callback).retryPin(status)) {
						throw e;
					}
				}
			}
		}

		private boolean hasPinError(Throwable failure, String code) {
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				if (cause.getMessage() != null && java.util.regex.Pattern.compile("\\b" + code + "\\b")
						.matcher(cause.getMessage()).find()) {
					return true;
				}
			}
			return false;
		}

		private void clearAuthentication() {
			SignatureTokenConnection connection = authenticatedConnection;
			KeyStore.PasswordProtection password = authenticatedPassword;
			authenticatedConnection = null;
			authenticatedPassword = null;
			try {
				if (connection != null) {
					connection.close();
				}
			} finally {
				destroyPassword(password);
			}
		}

		@Override
		public SignatureValue sign(ToBeSigned value, DigestAlgorithm algorithm, DSSPrivateKeyEntry key) {
			return signWithPinRetry(key, token -> token.sign(value, algorithm, key));
		}

		@Override
		public SignatureValue sign(ToBeSigned value, SignatureAlgorithm algorithm, DSSPrivateKeyEntry key) {
			return signWithPinRetry(key, token -> token.sign(value, algorithm, key));
		}

		@Override
		public SignatureValue signDigest(Digest digest, DSSPrivateKeyEntry key) {
			return signWithPinRetry(key, token -> token.signDigest(digest, key));
		}

		@Override
		public SignatureValue signDigest(Digest digest, SignatureAlgorithm algorithm, DSSPrivateKeyEntry key) {
			return signWithPinRetry(key, token -> token.signDigest(digest, algorithm, key));
		}
	}
}
