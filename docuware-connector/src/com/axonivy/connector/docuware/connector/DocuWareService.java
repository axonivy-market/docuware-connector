package com.axonivy.connector.docuware.connector;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status.Family;
import jakarta.ws.rs.core.UriBuilder;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.apache.commons.lang3.StringUtils;
import org.glassfish.jersey.media.multipart.ContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.file.StreamDataBodyPart;
import org.xml.sax.SAXException;

import com.axonivy.connector.docuware.connector.auth.Configuration;
import com.axonivy.connector.docuware.connector.auth.GlobalVarConfiguration;
import com.axonivy.connector.docuware.connector.auth.Token;
import com.docuware.dev.schema._public.services.platform.CheckInReturnDocument;
import com.docuware.dev.schema._public.services.platform.Document;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import ch.ivyteam.ivy.application.app.Application;
import ch.ivyteam.ivy.bpm.error.BpmError;
import ch.ivyteam.ivy.data.cache.IDataCache;
import ch.ivyteam.ivy.data.cache.IDataCacheEntry;
import ch.ivyteam.ivy.environment.Ivy;
import ch.ivyteam.ivy.security.exec.Sudo;

public class DocuWareService {
	public static final String CLIENT_NAME = "DocuWare";
	public static final String CONFIG_KEY_PROPERTY = "configKey";
	public static final String X_REQUESTED_BY = "X-Requested-By";
	public static final String AXON_IVY_DOCUWARE_CONNECTOR = "AxonIvy Docuware Connector";

	// Pattern of global variables defining a DocuWare connection. The config key will be in group 1.
	protected static final Pattern CONFIG_PATTERN = Pattern.compile("%s[.]([^.]+)[.].+".formatted(GlobalVarConfiguration.DOCUWARE_CONNECTOR_VAR));
	protected static final Pattern DATE_PATTERN = Pattern.compile("/Date\\(([0-9]+)\\)/");
	protected static final String PROPERTIES_FILE_NAME = "document";
	protected static final String PROPERTIES_FILE_EXTENSION = ".json";
	protected static final String PROPERTIES_FILE_CHARSET = "UTF-8";
	protected static final String CONTENT_DISPOSITION = "Content-Disposition";
	protected static final String RESPONSE_XML_ERROR_NODE = "Error";
	protected static final String RESPONSE_XML_MESSAGE_NODE = "Message";
	protected static final String STORE_DIALOG_ID = "storeDialogId";
	protected static final DocuWareService INSTANCE = new DocuWareService();
	protected static ObjectMapper objectMapper;
	public static final String DOCUWARE_ERROR = "docuware:connector:";

	public static final String ACCESS_TOKEN_REQUEST_GRANT_TYPE = "grant_type";
	public static final String ACCESS_TOKEN_REQUEST_CLIENT_ID = "client_id";
	public static final String ACCESS_TOKEN_REQUEST_SCOPE = "scope";
	public static final String ACCESS_TOKEN_REQUEST_TOKEN = "token";
	public static final String ACCESS_TOKEN_REQUEST_IMPERSONATE_NAME = "impersonateName";
	public static final String AUTHORIZATION_CODE = "authorization_code";
	public static final String ACCESS_TOKEN_REQUEST_USERNAME = "username";
	public static final String ACCESS_TOKEN_REQUEST_PASSWORD = "password";
	public static final String RESPONSE_STATUS_CODE_ATTRIBUTE = "RestClientResponseStatusCode";

	public static DocuWareService get() {
		return INSTANCE;
	}

	/**
	 * Get all available Docuware configurations.
	 * 
	 * @return
	 */
	public Collection<String> getConfigs() {
		// Search for all variables in our namespace containing at least one child variable.
		return Ivy.var().names().stream()
				.map(n -> CONFIG_PATTERN.matcher(n))
				.filter(m -> m.matches())
				.map(m -> m.group(1))
				.collect(Collectors.toSet());
	}

	/**
	 * Get the URL of a viewer usable for embedding. 
	 * 
	 * @param configKey
	 * @param organizationName
	 * @param loginToken
	 * @param cabinetId
	 * @param documentId
	 * @return
	 */
	public String getViewerUrl(String configKey, String organizationName, String loginToken, String cabinetId, String documentId) {
		var url = getIntegrationUrl(configKey, organizationName);

		var params = new LinkedHashMap<String, String>();

		params.put("p", "V");

		if(StringUtils.isNotBlank(loginToken)) {
			params.put("lct", loginToken);
		}
		if(StringUtils.isNotBlank(cabinetId)) {
			params.put("fc", cabinetId);
		}
		if(StringUtils.isNotBlank(documentId)) {
			params.put("did", documentId);
		}

		var clear = params.entrySet().stream().map(e -> "%s=%s".formatted(e.getKey(), e.getValue())).collect(Collectors.joining("&"));

		var ep = dwEncrypt(configKey, clear);

		url.queryParam("ep", ep);

		return url.toString();
	}

	/**
	 * Get the Integration URL for embedding DocuWare into an IFrame including an optional organizationGuid (if more than one org is available).
	 * 
	 * @param configKey
	 * @param organizationGuid 
	 * @return
	 */
	public UriBuilder getIntegrationUrl(String configKey, String organizationGuid) {
		return createUriBuilder(configKey, "WebClient", organizationGuid, "Integration");
	}


	/**
	 * Create a URIBuilder into DowuWare with pathSegments.
	 * 
	 * @param configKey
	 * @param pathSegments
	 * @return
	 */
	public UriBuilder createUriBuilder(String configKey, String...pathSegments) {
		var cfg = Configuration.getKnownConfigurationOrDefault(configKey);
		try {
			var builder = UriBuilder.fromPath(cfg.getUrl());
			addPathSegments(builder, pathSegments);
			return builder;
		} catch (Exception e) {
			throw BpmError
			.create(DOCUWARE_ERROR + "invalidurlformat")
			.withCause(e)
			.withMessage("Could not convert '%s' to a valid integration URL for configKey '%s' and path segments: %s".formatted(cfg.getUrl(), configKey, String.join(", ", pathSegments)))
			.build();
		}

	}

	/**
	 * Convenience function to build URLs.
	 * 
	 * @param builder
	 * @param pathSegments
	 * @return
	 */
	protected UriBuilder addPathSegments(UriBuilder builder, String...pathSegments) {
		for (String pathSegment : pathSegments) {
			if(StringUtils.isNotBlank(pathSegment)) {
				builder.path(pathSegment);
			}
		}
		return builder;
	}


	/**
	 * Special variant of Base64 URL encoding with padding digit instead of '=' characters.
	 * 
	 * @param input
	 * @return
	 */
	public String dwUrlEncode(byte[] input) {
		if (input == null || input.length < 1) {
			return null;
		}

		var inputBase64 = Base64.getEncoder().encodeToString(input);

		var buf = new StringBuffer(inputBase64);
		var cnt = 0;
		while(buf.length() > 0 && buf.charAt(buf.length() - 1) == '=') {
			buf.deleteCharAt(buf.length() - 1);
			cnt++;
		}
		buf.append((char)('0' + cnt));

		return buf.toString().replace('+', '-').replace('/', '_');
	}

	/**
	 * Special variant of Base64 URL decoding with padding digit instead of '=' characters.
	 * 
	 * @param input
	 * @return
	 */
	public byte[] dwUrlDecode(String input) {
		if (input == null || input.length() < 1) {
			return null;
		}

		var buf = new StringBuffer(input.replace('-', '+').replace('_', '/'));

		int last = buf.length() - 1;
		var cnt = buf.charAt(last) - '0';
		buf.deleteCharAt(last);
		while(cnt-- > 0) {
			buf.append('=');
		}

		return Base64.getDecoder().decode(buf.toString());
	}




	/**
	 * Get a {@link Cipher}.
	 * 
	 * Use constants {@link Cipher#ENCRYPT_MODE} or {@link Cipher#DECRYPT_MODE} to determine the mode.
	 * 
	 * Key and Iv parameter needed for the Cipher are determined by building the SHA-512 hash of the password
	 * and taking the first 256 bits for the key and the next 128 bits for the Iv parameter.
	 * 
	 * <b>Do not "modernize" this transformation.</b> AES/CBC/PKCS5Padding with a 128-bit IV is the wire
	 * format that DocuWare itself uses for the encrypted <code>ep</code> parameter of integration URLs
	 * (<code>DocuWare.Gapi.Utils.Web.DWIntegration</code>). Switching to an authenticated mode such as
	 * AES/GCM makes DocuWare reject every integration URL with <code>EX_INVALID_PASS_PHRASE</code>, because
	 * it can no longer decrypt what we send. This happened once already, see MARP-4159. A round-trip test of
	 * {@link #dwEncrypt(String, String)} and {@link #dwDecrypt(String, String)} cannot catch that regression --
	 * only an integration URL opened against a real DocuWare can.
	 * 
	 * @param configKey
	 * @param mode
	 * @return
	 */
	public Cipher getCipher(String configKey, int mode) {

		var cfg = Configuration.getKnownConfigurationOrDefault(configKey);

		Cipher cipher = null;
		var passphrase = cfg.getIntegrationPassphrase();
		if(StringUtils.isBlank(passphrase)) {
			BpmError
			.create(DOCUWARE_ERROR + "missingintegrationpassphrase")
			.withMessage("Integration Passphrase was not set.")
			.throwError();
		}

		try {
			cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
			var md = MessageDigest.getInstance("SHA-512");
			md.reset();

			var passphraseSHA512 = md.digest(passphrase.getBytes(StandardCharsets.UTF_8));

			// Split Hash into key and iv
			int keySize = 256 / 8;
			int ivSize = 128 / 8;
			byte[] key = Arrays.copyOfRange(passphraseSHA512, 0, keySize);
			byte[] iv = Arrays.copyOfRange(passphraseSHA512, keySize, keySize + ivSize);

			var secretKeySpec = new SecretKeySpec(key, "AES");
			var ivParameter = new IvParameterSpec(iv);

			cipher.init(mode, secretKeySpec, ivParameter);
		} catch (Exception e) {
			BpmError
			.create(DOCUWARE_ERROR + "ciphercreationerror")
			.withCause(e)
			.withMessage("Error while creating the cipher.")
			.throwError();
		}
		return cipher;
	}

	/**
	 * Encrypt a String.
	 * 
	 * @param configKey
	 * @param clear
	 * @return
	 */
	public String dwEncrypt(String configKey, String clear) {
		String encoded = null;
		var cipher = getCipher(configKey, Cipher.ENCRYPT_MODE);

		try {
			var encrypted = cipher.doFinal(clear.getBytes("UTF-8"));
			encoded = dwUrlEncode(encrypted);
		} catch (Exception e) {
			BpmError
			.create(DOCUWARE_ERROR + "encrypterror")
			.withCause(e)
			.withMessage("Error while encrypting.")
			.throwError();
		}

		return encoded;
	}

	/**
	 * Decrypt a String.
	 * 
	 * @param configKey
	 * @param encrypted
	 * @return
	 */
	public String dwDecrypt(String configKey, String encrypted) {
		String decrypted = null;

		var cipher = getCipher(configKey, Cipher.DECRYPT_MODE);

		try {
			var decoded = dwUrlDecode(encrypted);
			var decryptedBytes = cipher.doFinal(decoded);
			decrypted = new String(decryptedBytes, StandardCharsets.UTF_8);
		} catch (Exception e) {
			BpmError
			.create(DOCUWARE_ERROR + "decrypterror")
			.withCause(e)
			.withMessage("Error while decrypting.")
			.throwError();
		}

		return decrypted;
	}

	/**
	 * Clear all cached configurations and tokens.
	 */
	public String clearCaches() {
		try (var sw = new StringWriter();
				var pw = new PrintWriter(sw)) {
			var cache = IDataCache.of(Application.current());

			pw.println("Removing caches:");
			Stream.of(Configuration.APP_ATT_CONFIG_PREFIX, Configuration.APP_ATT_TOKEN_PREFIX)
					.map(cache::getGroup)
					.filter(Objects::nonNull)
					.forEach(group -> {
						group.getEntries().stream()
								.map(IDataCacheEntry::getIdentifier)
								.sorted()
								.forEach(pw::println);
						cache.invalidateGroup(group);
					});

			return sw.toString();
		} catch (IOException e) {
			throw new RuntimeException("Error while removing caches.", e);
		}
	}

	/**
	 * Get all cached tokens and configurations.
	 * 
	 * @return
	 */
	public Map<String, Object> getCaches() {
		var cache = IDataCache.of(Application.current());
		return Stream.of(Configuration.APP_ATT_CONFIG_PREFIX, Configuration.APP_ATT_TOKEN_PREFIX)
				.map(cache::getGroup)
				.filter(Objects::nonNull)
				.flatMap(g -> g.getEntries().stream())
				.collect(Collectors.toMap(IDataCacheEntry::getIdentifier, IDataCacheEntry::getValue));
	}

	/**
	 * Get the cached token.
	 * 
	 * @param cfg
	 * @return
	 */
	public Token getCachedToken(Configuration cfg) {
		return getCachedToken(cfg.tokenCacheKey());
	}

	/**
	 * Get the cached token by the cache key.
	 * 
	 * Note: this function is probably only useful for testing. You should most likely use {@link #getCachedToken(Configuration)}.
	 * 
	 * 
	 * @param cfg
	 * @return
	 */
	public Token getCachedToken(String cacheKey) {
		Token token = null;
		try {
			token = Sudo.call(() -> {
				var entry = IDataCache.of(Application.current()).getEntry(Configuration.APP_ATT_TOKEN_PREFIX, cacheKey);
				return entry == null ? null : (Token) entry.getValue();
			});
		} catch (ClassCastException e) {
			Ivy.log().error("Cache contained an old version of the token class, ignoring it.");
		} catch (Exception e) {
			BpmError.create(DocuWareService.DOCUWARE_ERROR + "gettoken")
			.withMessage("Could not get token '%s'.".formatted(cacheKey))
			.withCause(e)
			.throwError();
		}
		return token;
	}

	/**
	 * Set the cached token to the grant-type specific store.
	 * 
	 * @param cfg
	 * @param token
	 */
	public void setCachedToken(Configuration cfg, Token token) {
		try {
			Sudo.call(() -> IDataCache.of(Application.current())
					.setEntry(Configuration.APP_ATT_TOKEN_PREFIX, cfg.tokenCacheKey(), token));
		} catch (Exception e) {
			BpmError.create(DocuWareService.DOCUWARE_ERROR + "putconfig")
			.withMessage("Could not set token '%s'.".formatted(cfg.tokenCacheKey()))
			.withCause(e)
			.throwError();		
		}
	}

	/**
	 * Get a login token.
	 * 
	 * @param configKey
	 * @return
	 */
	public String getLoginTokenString(String configKey) {
		return getLoginTokenResponse(configKey).readEntity(String.class);
	}

	/**
	 * Get a login token.
	 * 
	 * @param configKey
	 * @return
	 */
	public Response getLoginTokenResponse(String configKey) {
		var client = getClient(configKey);
		Response response = null;
		response = client
				.path("Organization/LoginToken")
				.request(MediaType.APPLICATION_JSON)
				.post(Entity.json("""
						{
						  "TargetProducts": ["PlatformService"],
						  "Usage": "Multi",
						  "Lifetime": "1.00:00:00"
						}
						"""));
		throwErrorIfUnsuccessful(response);

		return response;
	}

	/**
	 * Perform upload document call.
	 * 
	 * @param target
	 * @param fileStream
	 * @param fileName
	 * @param properties
	 * @return
	 * @throws IOException
	 */
	public Document upload(WebTarget target, InputStream fileStream, String fileName, DocuWareProperties properties) throws IOException {
		var propertiesStream = new ByteArrayInputStream(writeObjectAsJsonBytes(properties));
		Document document = null;

		try (var multiPart = new FormDataMultiPart()) {
			multiPart
			.bodyPart(new StreamDataBodyPart(PROPERTIES_FILE_NAME, propertiesStream, "Properties.json", MediaType.APPLICATION_JSON_TYPE))
			.bodyPart(new StreamDataBodyPart("File[]", fileStream, fileName));

			var response = target
					.request()
					.header("X-Requested-By", "ivy")
					.header("MIME-Version", "1.0")
					.header("Accept", "application/xml")
					.post(Entity.entity(multiPart, multiPart.getMediaType()));

			throwErrorIfUnsuccessful(response);
			document = response.readEntity(Document.class);

			response.close();
		}
		return document;
	}

	/**
	 * Perform checkin from file system call.
	 * 
	 * @param target
	 * @param params
	 * @param fileName
	 * @param file
	 * @return
	 * @throws IOException
	 */
	public Document checkInFromFileSystem(WebTarget target, DocuWareCheckInActionParameters params, String fileName, InputStream file) throws IOException {
		Document document = null;

		var checkIn = new ByteArrayInputStream(writeObjectAsJsonBytes(params));

		try (var multiPart = new FormDataMultiPart()) {
			multiPart
			.bodyPart(new StreamDataBodyPart("CheckIn", checkIn, "CheckIn.json", MediaType.APPLICATION_JSON_TYPE))
			.bodyPart(new StreamDataBodyPart("File[]", file, fileName));

			var response = target.request().post(Entity.entity(multiPart, multiPart.getMediaType()));
			throwErrorIfUnsuccessful(response);
			document = response.readEntity(Document.class);
		} 
		return document;
	}

	/**
	 * Create check-in parameters.
	 * 
	 * @param checkInReturnDocument
	 * @param comments
	 * @param major
	 * @param minor
	 * @return
	 */
	public DocuWareCheckInActionParameters createCheckInActionParameters(CheckInReturnDocument checkInReturnDocument, String comments, int major, int minor) {
		var params = new DocuWareCheckInActionParameters();
		params.setCheckInReturnDocument(checkInReturnDocument);
		params.setComments(comments);
		var version = new DocuWareDocumentVersion();
		version.setMajor(major);
		version.setMinor(minor);
		params.setDocumentVersion(version);

		return params;
	}


	/**
	 * Check a response for successful answer and if not, throw an error with a reason if any is available.
	 * 
	 * @param response
	 */
	public void throwErrorIfUnsuccessful(Response response) {
		if(response.getStatusInfo().getFamily() != Family.SUCCESSFUL) {
			var errXml = response.readEntity(String.class);
			var error = BpmError
					.create(DOCUWARE_ERROR + "callfailed")
					.withMessage("DocuWare Service call failed")
					.withAttribute(DocuWareService.RESPONSE_STATUS_CODE_ATTRIBUTE, response.getStatus());

			try {
				var inputStream = new ByteArrayInputStream(errXml.getBytes(StandardCharsets.UTF_8));
				var factory = DocumentBuilderFactory.newInstance();
				factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
				factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
				factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
				var doc = factory.newDocumentBuilder().parse(inputStream);
				var element = doc.getDocumentElement();
				if (element != null && element.getNodeName() != null && element.getNodeName().contains(RESPONSE_XML_ERROR_NODE)) {
					var children = element.getChildNodes();
					for (var n = 0; n < children.getLength(); n++) {
						var node = children.item(n);
						if (node.getNodeName() != null && node.getNodeName().contains(RESPONSE_XML_MESSAGE_NODE)) {
							var message = node.getTextContent();
							if (StringUtils.isNotBlank(message)) {
								error.withMessage(message);
								break;
							}
						}
					}
				}
			} catch (ParserConfigurationException | SAXException | IOException e) {
				error.withCause(e);
			}

			throw error.build();
		}
	}

	/**
	 * Get the filename from the response's content disposition header according to RFC 5987.
	 * 
	 * @param response
	 * @return
	 */
	public String getFilenameFromResponseHeader(Response response) {
		String filename = null;
		if (response != null) {
			var disposition = response.getHeaderString(CONTENT_DISPOSITION);

			try {
				var cd = new ContentDisposition(disposition);
				filename = cd.getFileName(true);
			} catch (ParseException e) {
				BpmError
				.create(DOCUWARE_ERROR + "invalidfilename")
				.withMessage("Could not extract filename of %s header value '%s'".formatted(CONTENT_DISPOSITION, disposition))
				.throwError();
			}
		}
		return filename;
	}

	/**
	 * Get the URL of a viewer usable for embedding. 
	 * 
	 * @param configKey
	 * @param organizationName
	 * @param loginToken
	 * @param cabinetId
	 * @return
	 */
	public String getCabinetResultListAndViewerUrl(String configKey, String organizationName, String loginToken, String cabinetId) {
		var url = getIntegrationUrl(configKey, organizationName);

		var params = new LinkedHashMap<String, String>();

		params.put("p", "RLV");

		if(StringUtils.isNotBlank(loginToken)) {
			params.put("lct", loginToken);
		}
		if(StringUtils.isNotBlank(cabinetId)) {
			params.put("fc", cabinetId);
		}

		var clear = params.entrySet().stream().map(e -> "%s=%s".formatted(e.getKey(), e.getValue())).collect(Collectors.joining("&"));

		var ep = dwEncrypt(configKey, clear);

		url.queryParam("ep", ep);

		return url.toString();
	}

	/**
	 * Get the client for a configuration.
	 * 
	 * @param configKey
	 * @return
	 */
	public WebTarget getClient(String configKey) {
		return Ivy.rest().client(CLIENT_NAME).property(CONFIG_KEY_PROPERTY, Configuration.knownOrDefaultKey(configKey));
	}

	/**
	 * Serializes {@link DocuWareProperties} to {@link String}
	 *
	 * @param properties
	 * @return
	 * @throws JsonProcessingException
	 */
	public String serializeProperties(DocuWareProperties properties) throws JsonProcessingException {
		return JsonUtils.getObjectMapper().writeValueAsString(properties);
	}

	/**
	 * Serializes {@link DocuWarePropertiesUpdate} to {@link String}
	 *
	 * @param properties
	 * @return
	 * @throws JsonProcessingException
	 */
	public String serializeProperties(DocuWarePropertiesUpdate properties) throws JsonProcessingException {
		return JsonUtils.getObjectMapper().writeValueAsString(properties);
	}

	/**
	 * Convert an Object to JSON.
	 * @param entity
	 * @return
	 */
	public byte[] writeObjectAsJsonBytes(Object entity) {
		try {
			return JsonUtils.getObjectMapper().writeValueAsBytes(entity);
		} catch (JsonProcessingException e) {
			Ivy.log().warn(e.getMessage());
		}
		return null;
	}

	
}
